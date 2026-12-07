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
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * LLM-driven MCP audit: the model gets the MCP server's tools and decides which to call and what
 * to propose. Every call goes through the {@link AgentToolbox} guardrails (policy thresholds,
 * proposals only for targets with evidence from this audit, no duplicates), the loop has a step
 * limit, and proposals are only PENDING: a human approves every sanction.
 */
@Slf4j
@Component
public class LlmToolAgent {

    public record Result(int steps, List<String> toolCalls, List<String> proposalsFiled,
                         List<String> proposalsRejected, int alreadyProposed, String summary) {}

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
    private final AgentToolbox toolbox;
    private final ObjectMapper objectMapper;
    private final int maxSteps;

    public LlmToolAgent(McpClient mcp, OllamaChatClient llm, AgentToolbox toolbox, ObjectMapper objectMapper,
                        @Value("${agent.max-steps:8}") int maxSteps) {
        this.mcp = mcp;
        this.llm = llm;
        this.toolbox = toolbox;
        this.objectMapper = objectMapper;
        this.maxSteps = maxSteps;
    }

    /**
     * Runs one audit. The caller must already have initialized the MCP session.
     *
     * @param proposedKeys "ACTION:target" keys already proposed by this agent (updated in place)
     * @throws OllamaChatClient.LlmException if the model cannot be used (caller falls back to rules)
     */
    public Result runAudit(Set<String> proposedKeys) {
        ArrayNode tools = toolbox.toOllamaTools(mcp.listTools());
        ArrayNode messages = objectMapper.createArrayNode();
        messages.addObject().put("role", "system").put("content", SYSTEM_PROMPT);
        messages.addObject().put("role", "user").put("content",
                "Run the surveillance audit now (" + Instant.now() + ").");

        // traders/tickers seen in surveillance results during this audit -> actions allowed on them
        Map<String, Set<String>> evidence = new HashMap<>();
        List<String> toolCalls = new ArrayList<>();
        List<String> filed = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        int alreadyProposed = 0;
        String reasonTag = "[AI " + llm.model() + "]";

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
                JsonNode args = toolbox.parseArguments(call.path("function").path("arguments"));
                toolCalls.add(name + args);
                log.info("[Node-8 LLM agent] step {}: model called {} {}", step, name, args);

                AgentToolbox.Outcome outcome = toolbox.run(name, args, evidence, proposedKeys, reasonTag);
                switch (outcome.kind()) {
                    case PROPOSED -> filed.add(outcome.key());
                    case BLOCKED -> rejected.add(outcome.key() + " (" + outcome.detail() + ")");
                    case ALREADY_PROPOSED -> alreadyProposed++;
                    default -> { }
                }

                ObjectNode toolMessage = messages.addObject();
                toolMessage.put("role", "tool");
                toolMessage.put("tool_name", name);
                toolMessage.put("content", outcome.modelText());
            }
        }
        return new Result(maxSteps, toolCalls, filed, rejected, alreadyProposed,
                "Stopped after the step limit of " + maxSteps + ".");
    }
}
