package com.aegis.agent;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Autonomous SecOps loop (Node-8): every interval it reads the surveillance tools over MCP, turns
 * each anomaly into a sanction proposal, asks the LLM to justify it, and files it as PENDING via
 * the propose_enforcement MCP tool. It never enforces anything itself.
 */
@Slf4j
@Service
public class SecOpsAuditService {

    public record Finding(String targetId, String actionType, String evidence) {
        String key() {
            return actionType + ":" + targetId;
        }
    }

    public record AuditReport(String trigger, String status, Instant startedAt, Instant finishedAt,
                              int anomaliesFound, List<String> proposalsFiled, int alreadyProposed,
                              String error) {}

    private final McpClient mcp;
    private final LlmJustifier justifier;
    private final double spoofingMinRatio;
    private final int washMinTrades;
    private final int floodMinVelocity;

    private final AtomicBoolean running = new AtomicBoolean(false);
    // Proposals already filed by this agent instance; avoids re-asking the LLM every minute for
    // the same anomaly (governance also deduplicates, so a restart only costs one extra call)
    private final Set<String> proposedKeys = ConcurrentHashMap.newKeySet();
    private volatile AuditReport lastReport;

    public SecOpsAuditService(McpClient mcp, LlmJustifier justifier,
                              @Value("${agent.thresholds.spoofing-min-ratio:2.0}") double spoofingMinRatio,
                              @Value("${agent.thresholds.wash-min-trades:3}") int washMinTrades,
                              @Value("${agent.thresholds.flood-min-velocity:10}") int floodMinVelocity) {
        this.mcp = mcp;
        this.justifier = justifier;
        this.spoofingMinRatio = spoofingMinRatio;
        this.washMinTrades = washMinTrades;
        this.floodMinVelocity = floodMinVelocity;
    }

    @Scheduled(fixedDelayString = "${agent.interval-ms:60000}", initialDelayString = "${agent.initial-delay-ms:20000}")
    public void scheduledAudit() {
        runAudit("scheduled");
    }

    public AuditReport runAudit(String trigger) {
        Instant startedAt = Instant.now();
        if (!running.compareAndSet(false, true)) {
            return new AuditReport(trigger, "SKIPPED_AUDIT_ALREADY_RUNNING", startedAt, Instant.now(),
                    0, List.of(), 0, null);
        }
        try {
            log.info("[Node-8 SecOps] {} audit started via MCP", trigger);
            mcp.initialize();
            List<Finding> findings = collectFindings();

            List<String> filed = new ArrayList<>();
            int alreadyProposed = 0;
            for (Finding finding : findings) {
                if (proposedKeys.contains(finding.key())) {
                    alreadyProposed++;
                    continue;
                }
                String reason = justifier.justify(finding.evidence(), finding.actionType());
                JsonNode proposal = mcp.callTool("propose_enforcement", Map.of(
                        "targetId", finding.targetId(),
                        "actionType", finding.actionType(),
                        "reason", reason));
                proposedKeys.add(finding.key());
                filed.add(proposal.path("proposalId").asText("?") + " " + finding.key());
                log.warn("[Node-8 SecOps] Proposed {} on {}: {}", finding.actionType(), finding.targetId(), reason);
            }
            lastReport = new AuditReport(trigger, "AUDIT_COMPLETED", startedAt, Instant.now(),
                    findings.size(), filed, alreadyProposed, null);
        } catch (McpClient.McpException e) {
            log.warn("[Node-8 SecOps] Audit aborted: {}", e.getMessage());
            lastReport = new AuditReport(trigger, "MCP_UNAVAILABLE", startedAt, Instant.now(),
                    0, List.of(), 0, e.getMessage());
        } finally {
            running.set(false);
        }
        log.info("[Node-8 SecOps] Audit result: {}", lastReport);
        return lastReport;
    }

    public AuditReport getLastReport() {
        return lastReport;
    }

    private List<Finding> collectFindings() {
        // LinkedHashMap keyed by action+target: one proposal per target and action per audit
        Map<String, Finding> findings = new LinkedHashMap<>();

        for (JsonNode s : mcp.callTool("get_spoofing_suspects", Map.of("min_ratio", spoofingMinRatio))) {
            String userId = s.path("userId").asText();
            add(findings, new Finding(userId, "FREEZE_ACCOUNT", String.format(
                    "trader %s cancelled %d orders against %d fills (cancel-to-fill ratio %.2f), a spoofing pattern",
                    userId, s.path("totalCancelled").asInt(), s.path("totalFilled").asInt(),
                    s.path("cancelToFillRatio").asDouble())));
        }

        for (JsonNode ring : mcp.callTool("get_wash_trade_rings", Map.of("min_trades", washMinTrades))) {
            String a = ring.path("traderA").asText();
            String b = ring.path("traderB").asText();
            String evidence = String.format("traders %s and %s traded %s with each other %d times, a wash-trading ring",
                    a, b, ring.path("ticker").asText(), ring.path("crossTradesCount").asInt());
            add(findings, new Finding(a, "FREEZE_ACCOUNT", evidence));
            if (!a.equals(b)) {
                add(findings, new Finding(b, "FREEZE_ACCOUNT", evidence));
            }
        }

        for (JsonNode f : mcp.callTool("get_order_velocity_anomalies", Map.of("min_velocity", floodMinVelocity))) {
            String userId = f.path("userId").asText();
            add(findings, new Finding(userId, "THROTTLE_TRADER", String.format(
                    "trader %s peaked at %d orders per second, an order-flooding pattern",
                    userId, f.path("peakVelocityPerSecond").asInt())));
        }
        return new ArrayList<>(findings.values());
    }

    private static void add(Map<String, Finding> findings, Finding finding) {
        if (finding.targetId() != null && !finding.targetId().isBlank()) {
            findings.putIfAbsent(finding.key(), finding);
        }
    }
}
