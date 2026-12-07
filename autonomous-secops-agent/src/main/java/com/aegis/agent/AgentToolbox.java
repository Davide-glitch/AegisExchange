package com.aegis.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The MCP tools as the model sees them, and the guardrails every tool call the model chooses goes
 * through, in the scheduled audits and in the officer's chat alike. Whatever the model asks for:
 * <ul>
 *   <li>read tools run with the exchange's policy thresholds: they are shown to the model without
 *       parameters, and any value it passes is replaced (small models invent thresholds);</li>
 *   <li>a proposal is forwarded only for a trader or ticker that appeared in surveillance results
 *       gathered earlier in the same audit or conversation, and only with an action that fits the
 *       anomaly: FREEZE_ACCOUNT or THROTTLE_TRADER for a trader, HALT_TICKER for a ticker;</li>
 *   <li>the same target and action is not proposed twice;</li>
 *   <li>proposals are only PENDING: no tool can approve or enforce anything.</li>
 * </ul>
 */
@Slf4j
@Component
public class AgentToolbox {

    /** What became of one tool call. */
    public enum Kind { READ, PROPOSED, ALREADY_PROPOSED, BLOCKED, ERROR }

    /**
     * @param key           "ACTION:target" for propose_enforcement, otherwise null
     * @param sentArguments the arguments actually sent over MCP (null when nothing was sent)
     * @param result        the tool's JSON result (null when it failed or nothing was sent)
     * @param modelText     what the model is told about the outcome
     * @param detail        the guardrail's reason or the tool's error, if any
     */
    public record Outcome(String tool, Kind kind, String key, JsonNode sentArguments, JsonNode result,
                          String modelText, String detail, long millis) {}

    public static final String PROPOSE = "propose_enforcement";
    private static final int MAX_TOOL_RESULT_CHARS = 6000;
    private static final Set<String> USER_ACTIONS = Set.of("FREEZE_ACCOUNT", "THROTTLE_TRADER");

    private final McpClient mcp;
    private final ObjectMapper objectMapper;
    private final Map<String, Map<String, Object>> policyArguments;

    public AgentToolbox(McpClient mcp, ObjectMapper objectMapper,
                        @Value("${agent.thresholds.spoofing-min-ratio:2.0}") double spoofingMinRatio,
                        @Value("${agent.thresholds.wash-min-trades:3}") int washMinTrades,
                        @Value("${agent.thresholds.flood-min-velocity:10}") int floodMinVelocity) {
        this.mcp = mcp;
        this.objectMapper = objectMapper;
        this.policyArguments = Map.of(
                "get_spoofing_suspects", Map.of("min_ratio", spoofingMinRatio),
                "get_wash_trade_rings", Map.of("min_trades", washMinTrades),
                "get_order_velocity_anomalies", Map.of("min_velocity", floodMinVelocity));
    }

    /** MCP tool descriptors -> Ollama function-calling tool definitions. */
    public ArrayNode toOllamaTools(JsonNode mcpTools) {
        ArrayNode tools = objectMapper.createArrayNode();
        for (JsonNode t : mcpTools) {
            ObjectNode function = tools.addObject().put("type", "function").putObject("function");
            function.put("name", t.path("name").asText());
            function.put("description", t.path("description").asText());
            if (isReadOnly(t)) {
                // Thresholds are policy: hide them so the model cannot invent values
                ObjectNode noParams = objectMapper.createObjectNode().put("type", "object");
                noParams.putObject("properties");
                function.set("parameters", noParams);
            } else {
                function.set("parameters", t.path("inputSchema").deepCopy());
            }
        }
        return tools;
    }

    public static boolean isReadOnly(JsonNode mcpTool) {
        return mcpTool.path("annotations").path("readOnlyHint").asBoolean(false);
    }

    /** The model's arguments: an object, or a JSON string holding one (models differ). */
    public JsonNode parseArguments(JsonNode raw) {
        if (raw.isObject()) return raw;
        if (raw.isTextual()) {
            try {
                JsonNode parsed = objectMapper.readTree(raw.asText());
                if (parsed.isObject()) return parsed;
            } catch (Exception ignored) {
                // fall through to empty arguments
            }
        }
        return objectMapper.createObjectNode();
    }

    /**
     * Runs one tool call the model chose, within the guardrails.
     *
     * @param evidence     traders/tickers seen in surveillance results so far -> actions allowed on them (updated)
     * @param proposedKeys "ACTION:target" keys already proposed (updated)
     * @param reasonTag    put in front of the proposal's reason, e.g. "[AI qwen3:8b]"
     */
    public Outcome run(String name, JsonNode modelArguments, Map<String, Set<String>> evidence,
                       Set<String> proposedKeys, String reasonTag) {
        long start = System.nanoTime();
        if (PROPOSE.equals(name)) {
            String target = modelArguments.path("targetId").asText("").trim();
            String action = modelArguments.path("actionType").asText("").trim().toUpperCase();
            String key = action + ":" + target;
            String violation = guardrailViolation(evidence, target, action);
            if (violation != null) {
                log.warn("[Node-8 agent] guardrail rejected {}: {}", key, violation);
                return new Outcome(name, Kind.BLOCKED, key, null, null,
                        "Rejected by the agent's guardrail: " + violation, violation, millisSince(start));
            }
            if (proposedKeys.contains(key)) {
                return new Outcome(name, Kind.ALREADY_PROPOSED, key, null, null,
                        "Already proposed earlier; nothing to do.", null, millisSince(start));
            }
            ObjectNode arguments = objectMapper.createObjectNode()
                    .put("targetId", target)
                    .put("actionType", action)
                    .put("reason", reasonTag + " " + modelArguments.path("reason").asText("").trim());
            try {
                JsonNode result = call(name, arguments);
                proposedKeys.add(key);
                return new Outcome(name, Kind.PROPOSED, key, arguments, result, truncate(result.toString()), null, millisSince(start));
            } catch (McpClient.McpException e) {
                return new Outcome(name, Kind.ERROR, key, arguments, null, "Error: " + e.getMessage(), e.getMessage(), millisSince(start));
            }
        }
        // Read tools run with the configured policy thresholds, whatever the model passed
        JsonNode arguments = objectMapper.valueToTree(policyArguments.getOrDefault(name, Map.of()));
        try {
            JsonNode result = call(name, arguments);
            recordEvidence(name, result, evidence);
            return new Outcome(name, Kind.READ, null, arguments, result, truncate(result.toString()), null, millisSince(start));
        } catch (McpClient.McpException e) {
            return new Outcome(name, Kind.ERROR, null, arguments, null, "Error: " + e.getMessage(), e.getMessage(), millisSince(start));
        }
    }

    @SuppressWarnings("unchecked")
    private JsonNode call(String name, JsonNode arguments) {
        return mcp.callTool(name, objectMapper.convertValue(arguments, Map.class));
    }

    private static String guardrailViolation(Map<String, Set<String>> evidence, String target, String action) {
        if (target.isEmpty()) {
            return "targetId is missing";
        }
        Set<String> allowed = evidence.get(target);
        if (allowed == null) {
            return target + " does not appear in the surveillance results gathered so far";
        }
        if (!allowed.contains(action)) {
            return action + " is not allowed for " + target + " (allowed: " + allowed + ")";
        }
        return null;
    }

    /** Remembers which traders/tickers the surveillance tools reported, and which actions fit them. */
    private static void recordEvidence(String tool, JsonNode rows, Map<String, Set<String>> evidence) {
        if (rows == null || !rows.isArray()) return;
        for (JsonNode row : rows) {
            switch (tool) {
                case "get_spoofing_suspects", "get_order_velocity_anomalies" ->
                        allow(evidence, row.path("userId").asText(), USER_ACTIONS);
                case "get_wash_trade_rings" -> {
                    allow(evidence, row.path("traderA").asText(), USER_ACTIONS);
                    allow(evidence, row.path("traderB").asText(), USER_ACTIONS);
                    allow(evidence, row.path("ticker").asText(), Set.of("HALT_TICKER"));
                }
                default -> { }
            }
        }
    }

    private static void allow(Map<String, Set<String>> evidence, String target, Set<String> actions) {
        if (target != null && !target.isBlank()) {
            evidence.computeIfAbsent(target, t -> new HashSet<>()).addAll(actions);
        }
    }

    private static String truncate(String text) {
        return text.length() <= MAX_TOOL_RESULT_CHARS ? text : text.substring(0, MAX_TOOL_RESULT_CHARS) + "…(truncated)";
    }

    private static long millisSince(long startNanos) {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000);
    }
}
