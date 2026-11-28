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
 * Autonomous SecOps loop (Node-8). Every interval it audits the exchange over MCP and files
 * PENDING enforcement proposals; it never enforces anything itself.
 *
 * In "llm" mode (default) the model chooses which MCP tools to call and what to propose, within
 * the guardrails of {@link LlmToolAgent}. In "rules" mode, or when the model is unavailable, a
 * fixed procedure turns each anomaly into a proposal and the LLM only writes the justification.
 */
@Slf4j
@Service
public class SecOpsAuditService {

    public record Finding(String targetId, String actionType, String evidence) {
        String key() {
            return actionType + ":" + targetId;
        }
    }

    /**
     * @param mode       LLM_AGENT (the model chose the tools) or RULES (fixed procedure)
     * @param toolCalls  MCP tool calls the model made (LLM_AGENT mode only)
     * @param proposalsRejected proposals the guardrails blocked (LLM_AGENT mode only)
     * @param summary    the model's own summary, or why the rules mode was used
     */
    public record AuditReport(String trigger, String mode, String model, String status,
                              Instant startedAt, Instant finishedAt, int steps, List<String> toolCalls,
                              List<String> proposalsFiled, List<String> proposalsRejected,
                              int alreadyProposed, String summary, String error) {}

    private final McpClient mcp;
    private final LlmJustifier justifier;
    private final LlmToolAgent llmAgent;
    private final OllamaChatClient llm;
    private final boolean llmMode;
    private final double spoofingMinRatio;
    private final int washMinTrades;
    private final int floodMinVelocity;

    private final AtomicBoolean running = new AtomicBoolean(false);
    // Proposals already filed by this agent instance; avoids re-asking the LLM every minute for
    // the same anomaly (governance also deduplicates, so a restart only costs one extra call)
    private final Set<String> proposedKeys = ConcurrentHashMap.newKeySet();
    private volatile AuditReport lastReport;

    public SecOpsAuditService(McpClient mcp, LlmJustifier justifier, LlmToolAgent llmAgent, OllamaChatClient llm,
                              @Value("${agent.mode:llm}") String mode,
                              @Value("${llm.enabled:true}") boolean llmEnabled,
                              @Value("${agent.thresholds.spoofing-min-ratio:2.0}") double spoofingMinRatio,
                              @Value("${agent.thresholds.wash-min-trades:3}") int washMinTrades,
                              @Value("${agent.thresholds.flood-min-velocity:10}") int floodMinVelocity) {
        this.mcp = mcp;
        this.justifier = justifier;
        this.llmAgent = llmAgent;
        this.llm = llm;
        this.llmMode = llmEnabled && "llm".equalsIgnoreCase(mode.trim());
        this.spoofingMinRatio = spoofingMinRatio;
        this.washMinTrades = washMinTrades;
        this.floodMinVelocity = floodMinVelocity;
        log.info("[Node-8 SecOps] Agent mode: {}", llmMode ? "LLM_AGENT (" + llm.model() + " chooses the MCP tools)" : "RULES");
    }

    @Scheduled(fixedDelayString = "${agent.interval-ms:60000}", initialDelayString = "${agent.initial-delay-ms:20000}")
    public void scheduledAudit() {
        runAudit("scheduled");
    }

    /** Governance deduplicates anyway; forgetting lets a lifted sanction be proposed again. */
    @Scheduled(fixedDelayString = "${agent.forget-proposals-ms:600000}")
    public void forgetProposals() {
        proposedKeys.clear();
    }

    public AuditReport runAudit(String trigger) {
        Instant startedAt = Instant.now();
        if (!running.compareAndSet(false, true)) {
            return new AuditReport(trigger, llmMode ? "LLM_AGENT" : "RULES", llm.model(), "SKIPPED_AUDIT_ALREADY_RUNNING",
                    startedAt, Instant.now(), 0, List.of(), List.of(), List.of(), 0, null, null);
        }
        try {
            log.info("[Node-8 SecOps] {} audit started via MCP", trigger);
            mcp.initialize();
            String fallbackReason = null;
            if (llmMode) {
                try {
                    LlmToolAgent.Result r = llmAgent.runAudit(proposedKeys);
                    lastReport = new AuditReport(trigger, "LLM_AGENT", llm.model(), "AUDIT_COMPLETED",
                            startedAt, Instant.now(), r.steps(), r.toolCalls(), r.proposalsFiled(),
                            r.proposalsRejected(), r.alreadyProposed(), r.summary(), null);
                } catch (OllamaChatClient.LlmException e) {
                    fallbackReason = "LLM agent unavailable, used rules instead: " + e.getMessage();
                    log.warn("[Node-8 SecOps] {}", fallbackReason);
                }
            }
            if (!llmMode || fallbackReason != null) {
                lastReport = runRules(trigger, startedAt, fallbackReason);
            }
        } catch (McpClient.McpException e) {
            log.warn("[Node-8 SecOps] Audit aborted: {}", e.getMessage());
            lastReport = new AuditReport(trigger, llmMode ? "LLM_AGENT" : "RULES", llm.model(), "MCP_UNAVAILABLE",
                    startedAt, Instant.now(), 0, List.of(), List.of(), List.of(), 0, null, e.getMessage());
        } finally {
            running.set(false);
        }
        log.info("[Node-8 SecOps] Audit result: {}", lastReport);
        return lastReport;
    }

    public AuditReport getLastReport() {
        return lastReport;
    }

    /** Fixed procedure: call all read tools, apply fixed rules, ask the LLM only for the wording. */
    private AuditReport runRules(String trigger, Instant startedAt, String summary) {
        List<Finding> findings = collectFindings();
        List<String> filed = new ArrayList<>();
        int alreadyProposed = 0;
        for (Finding finding : findings) {
            if (proposedKeys.contains(finding.key())) {
                alreadyProposed++;
                continue;
            }
            String reason = justifier.justify(finding.evidence(), finding.actionType());
            mcp.callTool("propose_enforcement", Map.of(
                    "targetId", finding.targetId(),
                    "actionType", finding.actionType(),
                    "reason", reason));
            proposedKeys.add(finding.key());
            filed.add(finding.key());
            log.warn("[Node-8 SecOps] Proposed {} on {}: {}", finding.actionType(), finding.targetId(), reason);
        }
        return new AuditReport(trigger, "RULES", llm.model(), "AUDIT_COMPLETED", startedAt, Instant.now(),
                0, List.of(), filed, List.of(), alreadyProposed,
                summary != null ? summary : findings.size() + " anomalies found by the fixed rules", null);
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
