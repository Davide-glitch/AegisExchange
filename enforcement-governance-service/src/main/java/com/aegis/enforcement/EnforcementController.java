package com.aegis.enforcement;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.Schema;

import com.aegis.events.EnforcementPayload;
import com.aegis.events.MessageEnvelope;
import com.aegis.events.Topics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.core.Authentication;
import com.aegis.security.AegisRoles;
import com.aegis.security.AegisSecurity;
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
@Tag(name = "Governance", description = "Enforcement proposals: the AI proposes, a compliance officer approves")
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

    /**
     * @param requestedBy for machine callers: the identity they act for (the MCP server passes the
     *                    agent that called the tool); recorded in the audit trail only
     */
    public record ProposalRequest(
            @Schema(example = "spoofer-bot", description = "userId, or a stock for HALT_TICKER / RESUME_TICKER") String targetId,
            @Schema(example = "FREEZE_ACCOUNT", allowableValues = {"FREEZE_ACCOUNT", "THROTTLE_TRADER", "HALT_TICKER",
                    "UNFREEZE_ACCOUNT", "UNTHROTTLE_TRADER", "RESUME_TICKER"}) String actionType,
            @Schema(example = "Cancel-to-fill ratio 5.0 with 5 cancels and no fills") String reason,
            @Schema(description = "Machine callers only: the identity they act for (audit trail)", nullable = true) String requestedBy) {}

    private final ProposalRepository proposalRepo;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    @Operation(summary = "List proposals",
            description = "Roles: OFFICER, AGENT. Newest first, with status (PENDING, APPROVED, LIFTED), proposedBy "
                    + "and approvedBy (chain of custody).")
    @GetMapping
    public List<ProposalEntity> listProposals() {
        return proposalRepo.findAllByOrderByCreatedAtDesc();
    }

    /**
     * Files a PENDING proposal. A proposal for the same target and action that already exists
     * (pending or approved) is returned instead of creating a duplicate, because the agent
     * re-detects the same anomaly on every audit.
     */
    @Operation(summary = "File a proposal",
            description = "Roles: AGENT (sanctions only) or OFFICER (also lifts). Creates a PENDING proposal (201); "
                    + "nothing is enforced until an officer approves it. A pending or active proposal for the same "
                    + "target and action is returned instead of a duplicate (200).")
    @PostMapping
    public synchronized ResponseEntity<?> createProposal(@RequestBody ProposalRequest req, Authentication auth) {
        if (req == null || isBlank(req.targetId()) || isBlank(req.actionType())) {
            return ResponseEntity.badRequest().body(Map.of("error", "targetId and actionType are required"));
        }
        String actionType = req.actionType().trim().toUpperCase();
        if (!ACTION_TYPES.contains(actionType)) {
            return ResponseEntity.badRequest().body(Map.of("error", "actionType must be one of " + ACTION_TYPES));
        }
        // The AI may propose sanctions but never propose lifting one
        if (REVERSAL_OF.containsKey(actionType) && !AegisSecurity.hasRole(auth, AegisRoles.OFFICER)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error",
                    "Forbidden: only a compliance officer may lift a sanction (" + actionType + ")"));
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
                null,
                proposer(req, auth),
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
    @Operation(summary = "Approve and enforce a proposal",
            description = "Role: OFFICER only (the AI's AGENT token gets 403). Publishes the proposal to "
                    + "enforcement-events and marks it APPROVED only after the broker confirmed it (503 and still "
                    + "PENDING if the event bus is down). Approving a lift marks the original sanction LIFTED.")
    @PostMapping("/{id}/approve")
    public synchronized ResponseEntity<?> approveProposal(@PathVariable String id, Authentication auth) {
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
        proposal.setApprovedBy(auth.getName());
        String liftedSanction = REVERSAL_OF.get(proposal.getActionType());
        if (liftedSanction != null) {
            proposalRepo.findFirstByTargetIdAndActionTypeOrderByCreatedAtDesc(proposal.getTargetId(), liftedSanction)
                    .filter(s -> "APPROVED".equals(s.getStatus()))
                    .ifPresent(s -> { s.setStatus("LIFTED"); proposalRepo.save(s); });
        }
        log.warn("Proposal {} APPROVED by {}: {} on {} published to {}",
                id, auth.getName(), proposal.getActionType(), proposal.getTargetId(), Topics.ENFORCEMENT_EVENTS);
        return ResponseEntity.ok(proposalRepo.save(proposal));
    }

    /** "officer", or for a machine acting for another one "secops-agent via mcp-server". */
    private static String proposer(ProposalRequest req, Authentication auth) {
        String caller = auth.getName();
        if (AegisSecurity.hasRole(auth, AegisRoles.AGENT) && req.requestedBy() != null
                && req.requestedBy().matches("[A-Za-z0-9_-]{1,64}") && !req.requestedBy().equals(caller)) {
            return req.requestedBy() + " via " + caller;
        }
        return caller;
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
