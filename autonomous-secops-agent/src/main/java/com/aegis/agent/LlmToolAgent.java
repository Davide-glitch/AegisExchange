package com.aegis.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * LLM-driven MCP agent: the model gets the MCP server's tools and decides which to call and what
 * to propose. Code-level guardrails keep it safe whatever the model does:
 * <ul>
 *   <li>a proposal is only forwarded if its target appeared in surveillance results gathered
 *       during this audit (no hallucinated or arbitrary targets);</li>
 *   <li>accounts can only be frozen/throttled and tickers only halted;</li>
 *   <li>detection thresholds are exchange policy, not the model's choice: the read tools are
 *       shown to the model without parameters and the agent supplies the configured thresholds
 *       (small models otherwise invent values and miss anomalies);</li>
 *   <li>the same target+action is never proposed twice, and the loop has a step limit;</li>
 *   <li>proposals are only PENDING: a human approves every sanction.</li>
 * </ul>
 */
@Slf4j
@Component
public class LlmToolAgent {

    public record Result(int steps, List<String> toolCalls, List<String> proposalsFiled,
                         List<String> proposalsRejected, int alreadyProposed, String summary) {}

    private static final int MAX_TOOL_RESULT_CHARS = 6000;
    private static final Set<String> USER_ACTIONS = Set.of("FREEZE_ACCOUNT", "THROTTLE_TRADER");

    private static final String SYSTEM_PROMPT = """
            You are the autonomous SecOps agent of the AegisExchange stock exchange. You investigate \
            market abuse with the provided tools and file enforcement proposals. A human operator \
            approves or rejects every proposal, so propose only what the evidence supports.

            Procedure:
            1. Call get_spoofing_suspects, get_wash_trade_rings and get_order_velocity_anomalies \
            (they take no arguments; the exchange's thresholds are applied automatically).
            2. For every trader that appears in those results, call propose_enforcement once:
               - spoofing suspect -> FREEZE_ACCOUNT
               - each trader of a wash-trading ring -> FREEZE_ACCOUNT
               - order-velocity anomaly -> THROTTLE_TRADER
               The reason must be one sentence that cites the numbers from the tool results.
            3. Never propose anything for a trader that is not in the tool results. If the tools \
            find nothing, propose nothing.
            4. When you are done, reply with a short summary of what you found and proposed.""";

    private final McpClient mcp;
    private final OllamaChatClient llm;
    private final ObjectMapper objectMapper;
    private final int maxSteps;
    private final Map<String, Map<String, Object>> policyArguments;

    public LlmToolAgent(McpClient mcp, OllamaChatClient llm, ObjectMapper objectMapper,
                        @Value("${agent.max-steps:8}") int maxSteps,
                        @Value("${agent.thresholds.spoofing-min-ratio:2.0}") double spoofingMinRatio,
                        @Value("${agent.thresholds.wash-min-trades:3}") int washMinTrades,
                        @Value("${agent.thresholds.flood-min-velocity:10}") int floodMinVelocity) {
        this.mcp = mcp;
        this.llm = llm;
        this.objectMapper = objectMapper;
        this.maxSteps = maxSteps;
        this.policyArguments = Map.of(
                "get_spoofing_suspects", Map.of("min_ratio", spoofingMinRatio),
                "get_wash_trade_rings", Map.of("min_trades", washMinTrades),
                "get_order_velocity_anomalies", Map.of("min_velocity", floodMinVelocity));
    }

    /**
     * Runs one audit. The caller must already have initialized the MCP session.
     *
     * @param proposedKeys "ACTION:target" keys already proposed by this agent (updated in place)
     * @throws OllamaChatClient.LlmException if the model cannot be used (caller falls back to rules)
     */
    public Result runAudit(Set<String> proposedKeys) {
        ArrayNode tools = toOllamaTools(mcp.listTools());
        ArrayNode messages = objectMapper.createArrayNode();
        messages.addObject().put("role", "system").put("content", SYSTEM_PROMPT);
        messages.addObject().put("role", "user").put("content",
                "Run the surveillance audit now (" + Instant.now() + ").");

        // targets seen in surveillance results during this audit -> actions allowed on them
        Map<String, Set<String>> evidence = new HashMap<>();
        List<String> toolCalls = new ArrayList<>();
        List<String> filed = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        int alreadyProposed = 0;

        for (int step = 1; step <= maxSteps; step++) {
            JsonNode reply = llm.chat(messages, tools);
            ObjectNode assistant = ((ObjectNode) reply.deepCopy());
            assistant.remove("thinking"); // keep the context small
            messages.add(assistant);

            JsonNode calls = reply.path("tool_calls");
            if (!calls.isArray() || calls.isEmpty()) {
                String summary = reply.path("content").asText("").trim();
                return new Result(step, toolCalls, filed, rejected, alreadyProposed, summary);
            }

            for (JsonNode call : calls) {
                String name = call.path("function").path("name").asText();
                JsonNode args = parseArguments(call.path("function").path("arguments"));
                toolCalls.add(name + args);
                log.info("[Node-8 LLM agent] step {}: model called {} {}", step, name, args);

                String toolOutput;
                if ("propose_enforcement".equals(name)) {
                    String target = args.path("targetId").asText("").trim();
                    String action = args.path("actionType").asText("").trim().toUpperCase();
                    String key = action + ":" + target;
                    String violation = guardrailViolation(evidence, target, action);
                    if (violation != null) {
                        rejected.add(key + " (" + violation + ")");
                        log.warn("[Node-8 LLM agent] guardrail rejected {}: {}", key, violation);
                        toolOutput = "Rejected by the agent's guardrail: " + violation;
                    } else if (proposedKeys.contains(key)) {
                        alreadyProposed++;
                        toolOutput = "Already proposed earlier; nothing to do.";
                    } else {
                        ObjectNode proposalArgs = objectMapper.createObjectNode()
                                .put("targetId", target)
                                .put("actionType", action)
                                .put("reason", "[AI " + llm.model() + "] " + args.path("reason").asText("").trim());
                        toolOutput = callTool(name, proposalArgs);
                        if (!toolOutput.startsWith("Error")) {
                            proposedKeys.add(key);
                            filed.add(key);
                        }
                    }
                } else {
                    // Read tools run with the configured policy thresholds, whatever the model passed
                    JsonNode policyArgs = objectMapper.valueToTree(policyArguments.getOrDefault(name, Map.of()));
                    toolOutput = callTool(name, policyArgs);
                    recordEvidence(name, toolOutput, evidence);
                }

                ObjectNode toolMessage = messages.addObject();
                toolMessage.put("role", "tool");
                toolMessage.put("tool_name", name);
                toolMessage.put("content", truncate(toolOutput));
            }
        }
        return new Result(maxSteps, toolCalls, filed, rejected, alreadyProposed,
                "Stopped after the step limit of " + maxSteps + ".");
    }

    private String callTool(String name, JsonNode args) {
        try {
            Map<String, Object> arguments = objectMapper.convertValue(args, Map.class);
            return objectMapper.writeValueAsString(mcp.callTool(name, arguments));
        } catch (McpClient.McpException e) {
            return "Error: " + e.getMessage();
        } catch (Exception e) {
            return "Error: invalid tool arguments (" + e.getMessage() + ")";
        }
    }

    private String guardrailViolation(Map<String, Set<String>> evidence, String target, String action) {
        if (target.isEmpty()) {
            return "targetId is missing";
        }
        Set<String> allowed = evidence.get(target);
        if (allowed == null) {
            return target + " does not appear in any surveillance result of this audit";
        }
        if (!allowed.contains(action)) {
            return action + " is not allowed for " + target + " (allowed: " + allowed + ")";
        }
        return null;
    }

    /** Remembers which traders/tickers the surveillance tools reported, and which actions fit them. */
    private void recordEvidence(String tool, String output, Map<String, Set<String>> evidence) {
        JsonNode rows;
        try {
            rows = objectMapper.readTree(output);
        } catch (Exception e) {
            return; // an error message, not a result
        }
        if (!rows.isArray()) return;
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

    /** MCP tool descriptors -> Ollama function-calling tool definitions. */
    private ArrayNode toOllamaTools(JsonNode mcpTools) {
        ArrayNode tools = objectMapper.createArrayNode();
        for (JsonNode t : mcpTools) {
            ObjectNode function = tools.addObject().put("type", "function").putObject("function");
            function.put("name", t.path("name").asText());
            function.put("description", t.path("description").asText());
            if (t.path("annotations").path("readOnlyHint").asBoolean(false)) {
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

    private JsonNode parseArguments(JsonNode raw) {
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

    private static String truncate(String text) {
        return text.length() <= MAX_TOOL_RESULT_CHARS ? text : text.substring(0, MAX_TOOL_RESULT_CHARS) + "…(truncated)";
    }
}
