package com.aegis.enforcement;

import com.aegis.events.EnforcementPayload;
import com.aegis.events.MessageEnvelope;
import com.aegis.events.Topics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Human-in-the-loop governance: the SecOps agent files PENDING proposals, an operator approves
 * them, and only approved proposals are published to enforcement-events.
 */
@Slf4j
@RestController
@RequestMapping("/proposals")
@RequiredArgsConstructor
public class EnforcementController {

    public static final Map<String, String> REVERSAL_OF = Map.of(
            "UNFREEZE_ACCOUNT", "FREEZE_ACCOUNT",
            "UNTHROTTLE_TRADER", "THROTTLE_TRADER",
            "RESUME_TICKER", "HALT_TICKER");
    public static final Set<String> ACTION_TYPES = Set.of(
            "FREEZE_ACCOUNT", "THROTTLE_TRADER", "HALT_TICKER",
            "UNFREEZE_ACCOUNT", "UNTHROTTLE_TRADER", "RESUME_TICKER");

    public record ProposalRequest(String targetId, String actionType, String reason) {}

    private final ProposalRepository proposalRepo;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    @GetMapping
    public List<ProposalEntity> listProposals() {
        return proposalRepo.findAllByOrderByCreatedAtDesc();
    }

    /**
     * Files a PENDING proposal. A proposal for the same target and action that already exists
     * (pending or approved) is returned instead of creating a duplicate, because the agent
     * re-detects the same anomaly on every audit.
     */
    @PostMapping
    public synchronized ResponseEntity<?> createProposal(@RequestBody ProposalRequest req) {
        if (req == null || isBlank(req.targetId()) || isBlank(req.actionType())) {
            return ResponseEntity.badRequest().body(Map.of("error", "targetId and actionType are required"));
        }
        String actionType = req.actionType().trim().toUpperCase();
        if (!ACTION_TYPES.contains(actionType)) {
            return ResponseEntity.badRequest().body(Map.of("error", "actionType must be one of " + ACTION_TYPES));
        }
        String targetId = actionType.endsWith("_TICKER") ? req.targetId().trim().toUpperCase() : req.targetId().trim();

        Optional<ProposalEntity> existing =
                proposalRepo.findFirstByTargetIdAndActionTypeOrderByCreatedAtDesc(targetId, actionType);
        if (existing.isPresent()) {
            String status = existing.get().getStatus();
            boolean sanctionInEffect = "APPROVED".equals(status) && !REVERSAL_OF.containsKey(actionType);
            if ("PENDING".equals(status) || sanctionInEffect) {
                return ResponseEntity.ok(existing.get());
            }
            // LIFTED sanctions and already-applied lifts can be proposed again
        }

        ProposalEntity entity = new ProposalEntity(
                "prop-" + UUID.randomUUID().toString().substring(0, 8),
                targetId,
                actionType,
                truncate(req.reason()),
                "PENDING",
                Instant.now(),
                null
        );
        log.info("New PENDING proposal {}: {} on {}", entity.getProposalId(), actionType, targetId);
        return ResponseEntity.status(HttpStatus.CREATED).body(proposalRepo.save(entity));
    }

    /**
     * Approves a proposal and publishes it to enforcement-events. The proposal is marked APPROVED
     * only after the broker confirmed the event, so a Kafka outage leaves it PENDING (retryable)
     * instead of APPROVED-but-never-enforced. Approving twice does not re-publish.
     */
    @PostMapping("/{id}/approve")
    public synchronized ResponseEntity<?> approveProposal(@PathVariable String id) {
        ProposalEntity proposal = proposalRepo.findById(id).orElse(null);
        if (proposal == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Unknown proposal: " + id));
        }
        if ("APPROVED".equals(proposal.getStatus())) {
            return ResponseEntity.ok(proposal);
        }

        EnforcementPayload eventPayload = new EnforcementPayload(
                proposal.getProposalId(),
                proposal.getTargetId(),
                proposal.getActionType(),
                proposal.getReason(),
                "APPROVED",
                Instant.now()
        );
        MessageEnvelope<EnforcementPayload> envelope = MessageEnvelope.wrap(
                "CONTROL",
                "EnforcementActivated",
                Topics.ENFORCEMENT_EVENTS,
                proposal.getTargetId(),
                "node-6-enforcement",
                proposal.getProposalId(),
                eventPayload
        );

        try {
            kafkaTemplate.send(Topics.ENFORCEMENT_EVENTS, proposal.getTargetId(), envelope).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "Interrupted"));
        } catch (Exception e) {
            log.error("Failed to publish enforcement event for {}", id, e);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Event bus unavailable; proposal is still PENDING"));
        }

        proposal.setStatus("APPROVED");
        proposal.setApprovedAt(Instant.now());
        String liftedSanction = REVERSAL_OF.get(proposal.getActionType());
        if (liftedSanction != null) {
            proposalRepo.findFirstByTargetIdAndActionTypeOrderByCreatedAtDesc(proposal.getTargetId(), liftedSanction)
                    .filter(s -> "APPROVED".equals(s.getStatus()))
                    .ifPresent(s -> { s.setStatus("LIFTED"); proposalRepo.save(s); });
        }
        log.warn("Proposal {} APPROVED: {} on {} published to {}",
                id, proposal.getActionType(), proposal.getTargetId(), Topics.ENFORCEMENT_EVENTS);
        return ResponseEntity.ok(proposalRepo.save(proposal));
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String truncate(String reason) {
        if (reason == null) return "";
        return reason.length() <= ProposalEntity.MAX_REASON_LENGTH
                ? reason
                : reason.substring(0, ProposalEntity.MAX_REASON_LENGTH - 3) + "...";
    }
}
