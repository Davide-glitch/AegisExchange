package com.aegis.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

/**
 * The compliance officer's conversation with the agent (Node-8).
 *
 * <p>Each message starts a turn in the background: the local model reads the conversation, picks
 * MCP tools on Node-7 and answers. Every step is recorded as an event (the MCP handshake, each
 * decision of the model, each tools/call with its arguments and result, what a guardrail blocked),
 * so the console can show what the agent is doing while it does it.
 *
 * <p>The same {@link AgentToolbox} guardrails as the scheduled audits apply, and the agent can only
 * file PENDING proposals: approving stays with the officer.
 */
@Slf4j
@Service
public class AgentChatService {

    /**
     * One step of a conversation.
     *
     * @param type user, mcp (handshake), decision (what the model chose), tool (one tools/call),
     *             check (an answer no tool result backed was held back), answer or error
     */
    public record Event(int seq, String type, Instant at, String text, String tool, JsonNode data, Long millis) {}

    /**
     * @param phase      idle, connecting (MCP handshake), thinking (the model is deciding) or calling (a tool runs)
     * @param activeTool the tool being called while the phase is "calling"
     */
    public record View(String conversationId, String model, boolean busy, String phase, String activeTool,
                       List<Event> events) {}

    /** A message the agent can't take now; {@link #status()} is the HTTP status to answer with. */
    public static class ChatRefused extends RuntimeException {
        private final int status;

        public ChatRefused(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    static final int MAX_MESSAGE_CHARS = 1000;
    private static final int MAX_CONVERSATIONS = 32;
    private static final Duration IDLE_EXPIRY = Duration.ofMinutes(30);
    // Surveillance results older than this no longer justify a proposal
    private static final Duration EVIDENCE_EXPIRY = Duration.ofMinutes(15);
    private static final int MAX_EVENTS = 400;
    private static final int MAX_HISTORY_MESSAGES = 60;
    // History sent to the model; with the tool definitions and the answer it fits num_ctx 8192
    private static final int HISTORY_BUDGET_CHARS = 14_000;
    private static final int MAX_PREVIEW_CHARS = 2_500;

    // Messages about traders, abuse or sanctions must be answered from tool results (English and Romanian stems)
    private static final Pattern NEEDS_EVIDENCE = Pattern.compile(
            "(?iu)freez|throttl|halt|sanction|propos|suspen|\\bban\\b|block|spoof|wash|flood|velocity|manipul|abuse"
                    + "|suspic|suspect|anomal|investig|fraud|enforc|pending|trader-|-bot\\b|ingh|îngh|blocheaz|fraud");
    static final String GROUNDING_REMINDER = "(Message from the agent's code, not from the officer: you answered "
            + "without calling any tool. Call the tools that apply first, then answer only from their results.)";
    // "Propose for all anomalies": then any target with evidence may be proposed (English and Romanian)
    private static final Pattern ALL_TARGETS = Pattern.compile("(?iu)\\b(all|every|each|everyone|everything|toate|toti|toți|fiecare)\\b");

    private static final String SYSTEM_PROMPT = """
            You are the SecOps assistant of the AegisExchange stock exchange, chatting with %s, a human \
            compliance officer, in the officer's console. You reach the exchange only through your tools, \
            which the MCP server (Node-7) provides:
            - get_spoofing_suspects, get_wash_trade_rings, get_order_velocity_anomalies: live surveillance \
            results. The exchange's policy thresholds are applied automatically and cannot be changed here.
            - list_proposals: the enforcement proposals and their status.
            - propose_enforcement: files a PENDING proposal. It does nothing until the officer approves it \
            in the console. You can never approve, enforce or lift anything yourself.

            Rules:
            1. When the officer names a trader or a ticker, or asks about anomalies, market abuse, sanctions \
            or proposals, your first reply must be tool calls, not text. Answer only from the tools' results; \
            never invent traders, numbers or proposal ids.
            2. Filing proposals is your job; approving them is the officer's. When the officer asks you to \
            freeze, throttle or halt someone, first check the surveillance tools (unless you already did in \
            this conversation). If the target appears in the results, call propose_enforcement: spoofing \
            suspect or wash-trading trader -> FREEZE_ACCOUNT, order-velocity anomaly -> THROTTLE_TRADER, \
            ticker of a wash-trading ring -> HALT_TICKER, with a one-sentence reason that cites the numbers. \
            If the target does not appear, do not propose: explain that the surveillance results give no \
            evidence against it, and never propose a different target instead. Never propose on your own \
            initiative; ask the officer first.
            3. If a tool fails or a guardrail blocks a proposal, say so plainly and explain why.
            4. Greetings and general questions (what you can do, how the exchange or MCP works): answer \
            directly, without tools.
            5. Be brief: a few short lines or bullets. Answer in the language the officer writes in.
            Current time: %s.""";

    private final McpClient mcp;
    private final OllamaChatClient llm;
    private final AgentToolbox toolbox;
    private final ObjectMapper objectMapper;
    private final int maxSteps;
    private final Semaphore turns;
    private final Executor worker;
    private final Map<String, Conversation> conversations = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public AgentChatService(McpClient mcp, OllamaChatClient llm, AgentToolbox toolbox, ObjectMapper objectMapper,
                            @Value("${agent.chat.max-steps:6}") int maxSteps,
                            @Value("${agent.chat.max-parallel:2}") int maxParallel) {
        this(mcp, llm, toolbox, objectMapper, maxSteps, maxParallel, Executors.newVirtualThreadPerTaskExecutor());
    }

    /** {@code worker} runs the turns; tests pass a direct executor. */
    AgentChatService(McpClient mcp, OllamaChatClient llm, AgentToolbox toolbox, ObjectMapper objectMapper,
                     int maxSteps, int maxParallel, Executor worker) {
        this.mcp = mcp;
        this.llm = llm;
        this.toolbox = toolbox;
        this.objectMapper = objectMapper;
        this.maxSteps = maxSteps;
        this.turns = new Semaphore(Math.max(1, maxParallel));
        this.worker = worker;
    }

    @PreDestroy
    void shutdown() {
        if (worker instanceof ExecutorService executor) {
            executor.shutdownNow();
        }
    }

    /**
     * Records the officer's message and starts the agent's turn in the background.
     *
     * @param conversationId null (or unknown, or someone else's) starts a new conversation
     * @return the conversation, from the officer's message on
     * @throws ChatRefused 400 for an empty or too long message, 409 while the previous answer is
     *                     still being written, 429 when the agent is busy with other conversations
     */
    public View send(String owner, String conversationId, String message) {
        String text = message == null ? "" : message.strip();
        if (text.isEmpty()) {
            throw new ChatRefused(400, "The message is empty");
        }
        if (text.length() > MAX_MESSAGE_CHARS) {
            throw new ChatRefused(400, "The message is longer than " + MAX_MESSAGE_CHARS + " characters");
        }
        Conversation conversation = conversationId == null ? null : conversations.get(conversationId);
        if (conversation == null || !conversation.owner.equals(owner)) {
            conversation = open(owner);
        }
        if (!conversation.tryStart()) {
            throw new ChatRefused(409, "The agent is still answering your previous message");
        }
        if (!turns.tryAcquire()) {
            conversation.finish();
            throw new ChatRefused(429, "The agent is busy with another conversation; try again in a few seconds");
        }
        Event asked = conversation.add("user", text, null, null, null);
        Conversation c = conversation;
        try {
            worker.execute(() -> runTurn(c, owner, text));
        } catch (RejectedExecutionException e) {
            turns.release();
            c.finish();
            throw new ChatRefused(503, "The agent is shutting down");
        }
        return view(c, asked.seq() - 1);
    }

    /** The conversation's events after {@code after}, with what the agent is doing right now. */
    public View view(String owner, String conversationId, int after) {
        Conversation c = conversations.get(conversationId);
        if (c == null || !c.owner.equals(owner)) {
            throw new ChatRefused(404, "Unknown conversation: " + conversationId);
        }
        return view(c, after);
    }

    /** Forgets a conversation (the console's "New" button); a running turn finishes first. */
    public void forget(String owner, String conversationId) {
        conversations.computeIfPresent(conversationId, (id, c) -> c.owner.equals(owner) && !c.isBusy() ? null : c);
    }

    private View view(Conversation c, int after) {
        return new View(c.id, llm.model(), c.isBusy(), c.phase, c.activeTool, c.after(after));
    }

    private Conversation open(String owner) {
        Instant cutoff = Instant.now().minus(IDLE_EXPIRY);
        conversations.values().removeIf(c -> c.idleSince(cutoff));
        if (conversations.size() >= MAX_CONVERSATIONS) {
            // Make room by forgetting the conversation that has been idle the longest
            conversations.values().stream().filter(c -> !c.isBusy())
                    .min(Comparator.comparing(Conversation::lastActive))
                    .ifPresent(c -> conversations.remove(c.id));
        }
        if (conversations.size() >= MAX_CONVERSATIONS) {
            throw new ChatRefused(429, "Too many conversations are running; try again shortly");
        }
        byte[] bytes = new byte[4];
        random.nextBytes(bytes);
        Conversation c = new Conversation("chat-" + HexFormat.of().formatHex(bytes), owner, objectMapper.createArrayNode());
        conversations.put(c.id, c);
        return c;
    }

    // ------------------------------------------------------------------ the agent's turn

    private void runTurn(Conversation c, String officer, String message) {
        long turnStart = System.nanoTime();
        log.info("[Node-8 chat] {} asks: {}", officer, message.length() <= 200 ? message : message.substring(0, 200) + "…");
        try {
            int asked = c.history.size(); // index of this message: earlier answers come before it
            c.history.addObject().put("role", "user").put("content", message);
            if (c.evidenceAt != null && c.evidenceAt.isBefore(Instant.now().minus(EVIDENCE_EXPIRY))) {
                c.evidence.clear();
            }

            // MCP handshake (the server is stateless, so every turn may land on a restarted Node-7)
            c.setPhase("connecting", null);
            long start = System.nanoTime();
            JsonNode init = mcp.initialize();
            JsonNode mcpTools = mcp.listTools();
            Set<String> readOnlyTools = new HashSet<>();
            mcpTools.forEach(t -> { if (AgentToolbox.isReadOnly(t)) readOnlyTools.add(t.path("name").asText()); });
            c.add("mcp", "initialize → tools/list: " + mcpTools.size() + " tools", null,
                    handshake(init, mcpTools), millisSince(start));
            ArrayNode tools = toolbox.toOllamaTools(mcpTools);
            String reasonTag = "[AI " + llm.model() + ", chat with " + officer + "]";

            boolean toolsCalled = false;
            boolean reminded = false;
            for (int step = 1; step <= maxSteps; step++) {
                c.setPhase("thinking", null);
                start = System.nanoTime();
                JsonNode reply = llm.chat(requestMessages(c, officer), tools);
                long llmMillis = millisSince(start);
                ObjectNode assistant = (ObjectNode) reply.deepCopy();
                assistant.remove("thinking"); // keep the context small
                c.history.add(assistant);

                JsonNode calls = reply.path("tool_calls");
                if ((!calls.isArray() || calls.isEmpty()) && !toolsCalled && !reminded
                        && NEEDS_EVIDENCE.matcher(message).find()) {
                    // Grounding check: an answer about traders, abuse or sanctions that no tool result backs
                    // is held back once, and the model is told to look first
                    reminded = true;
                    c.history.remove(c.history.size() - 1);
                    c.history.addObject().put("role", "user").put("content", GROUNDING_REMINDER);
                    c.add("decision", llm.model() + " answered without calling a tool", null, decision(step, List.of()), llmMillis);
                    c.add("check", "answer held back: it was not based on any tool result, so the agent told the model "
                            + "to check the tools first", null, null, null);
                    continue;
                }
                if (!calls.isArray() || calls.isEmpty()) {
                    String answer = reply.path("content").asText("").replaceAll("(?s)<think>.*?</think>", "").strip();
                    c.add("decision", llm.model() + " wrote the answer", null, decision(step, List.of()), llmMillis);
                    c.add("answer", answer.isEmpty() ? "(The model returned an empty answer. Please ask again.)" : answer,
                            null, null, millisSince(turnStart));
                    return;
                }

                toolsCalled = true;
                List<String> names = new ArrayList<>();
                calls.forEach(call -> names.add(call.path("function").path("name").asText()));
                c.add("decision", llm.model() + " chose " + String.join(", ", names), null, decision(step, names), llmMillis);

                for (JsonNode call : calls) {
                    String name = call.path("function").path("name").asText();
                    JsonNode args = toolbox.parseArguments(call.path("function").path("arguments"));
                    c.setPhase("calling", name);
                    String unasked = AgentToolbox.PROPOSE.equals(name)
                            ? notAskedFor(c, asked, message, args.path("targetId").asText("").trim()) : null;
                    AgentToolbox.Outcome outcome = unasked != null
                            ? new AgentToolbox.Outcome(name, AgentToolbox.Kind.BLOCKED,
                                    args.path("actionType").asText("").trim().toUpperCase() + ":" + args.path("targetId").asText("").trim(),
                                    null, null, "Rejected by the agent's guardrail: " + unasked, unasked, 0)
                            : toolbox.run(name, args, c.evidence, c.proposedKeys, reasonTag);
                    if (outcome.kind() == AgentToolbox.Kind.READ) {
                        c.evidenceAt = Instant.now();
                    }
                    c.add("tool", summary(outcome), name,
                            toolData(outcome, args, step, readOnlyTools.contains(name)), outcome.millis());
                    c.history.addObject().put("role", "tool").put("tool_name", name).put("content", outcome.modelText());
                }
            }
            c.add("answer", "I stopped after " + maxSteps + " steps without a final answer. Please ask a narrower question.",
                    null, null, millisSince(turnStart));
        } catch (McpClient.McpException e) {
            c.add("error", "I can't reach the MCP server (Node-7), so I have no tools right now: " + e.getMessage(),
                    null, null, millisSince(turnStart));
        } catch (OllamaChatClient.LlmException e) {
            c.add("error", "The language model is unavailable (" + e.getMessage()
                    + "). The scheduled audits keep running in rules mode.", null, null, millisSince(turnStart));
        } catch (RuntimeException e) {
            log.error("[Node-8 chat] turn failed", e);
            c.add("error", "Unexpected error: " + e.getMessage(), null, null, millisSince(turnStart));
        } finally {
            pruneHistory(c);
            c.finish();
            turns.release();
        }
    }

    /**
     * In the chat the agent acts for the officer, so it may only propose a target the officer named, a
     * target it pointed out itself before the officer's message (the officer then agreed), or any
     * target when the officer asks for all anomalies. Returns why not, or null when it may.
     * The evidence rules of {@link AgentToolbox} still apply on top.
     */
    private static String notAskedFor(Conversation c, int asked, String message, String target) {
        if (target.isEmpty() || ALL_TARGETS.matcher(message).find()) {
            return null;
        }
        String wanted = target.toLowerCase(Locale.ROOT);
        for (int i = 0; i < c.history.size(); i++) {
            JsonNode m = c.history.get(i);
            String role = m.path("role").asText();
            String content = m.path("content").asText("");
            boolean officerMessage = "user".equals(role) && !GROUNDING_REMINDER.equals(content);
            boolean earlierAnswer = "assistant".equals(role) && i < asked;
            if ((officerMessage || earlierAnswer) && content.toLowerCase(Locale.ROOT).contains(wanted)) {
                return null;
            }
        }
        return "the officer did not ask for " + target + " (in the chat the agent proposes only targets the officer "
                + "named or agreed to, or every anomaly when asked for all)";
    }

    /** System prompt + the most recent history that fits the budget, starting at an officer's message. */
    private ArrayNode requestMessages(Conversation c, String officer) {
        ArrayNode messages = objectMapper.createArrayNode();
        messages.addObject().put("role", "system").put("content", SYSTEM_PROMPT.formatted(officer, Instant.now()));
        ArrayNode history = c.history;
        int lastUser = lastUserMessage(history);
        int start = history.size();
        int used = 0;
        for (int i = history.size() - 1; i >= 0; i--) {
            int size = history.get(i).toString().length();
            if (i < lastUser && used + size > HISTORY_BUDGET_CHARS) break; // the current turn is always kept
            used += size;
            start = i;
        }
        // A tool result without the call that asked for it confuses the model: begin at an officer's message
        while (start < lastUser && !"user".equals(history.get(start).path("role").asText())) {
            start++;
        }
        for (int i = start; i < history.size(); i++) {
            messages.add(history.get(i));
        }
        return messages;
    }

    private static int lastUserMessage(ArrayNode history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            if ("user".equals(history.get(i).path("role").asText())) return i;
        }
        return 0;
    }

    private static void pruneHistory(Conversation c) {
        ArrayNode history = c.history;
        if (history.size() <= MAX_HISTORY_MESSAGES) return;
        int cut = history.size() - MAX_HISTORY_MESSAGES;
        while (cut < history.size() && !"user".equals(history.get(cut).path("role").asText())) {
            cut++;
        }
        if (cut >= history.size()) return; // one giant turn: keep it
        for (int i = 0; i < cut; i++) {
            history.remove(0);
        }
    }

    // ------------------------------------------------------------------ event payloads

    private ObjectNode handshake(JsonNode init, JsonNode mcpTools) {
        ObjectNode data = objectMapper.createObjectNode();
        data.put("protocolVersion", init.path("protocolVersion").asText());
        JsonNode server = init.path("serverInfo");
        data.put("server", server.path("title").asText(server.path("name").asText()));
        ArrayNode list = data.putArray("tools");
        for (JsonNode t : mcpTools) {
            list.addObject()
                    .put("name", t.path("name").asText())
                    .put("title", t.path("title").asText())
                    .put("readOnly", AgentToolbox.isReadOnly(t));
        }
        return data;
    }

    private ObjectNode decision(int step, List<String> tools) {
        ObjectNode data = objectMapper.createObjectNode().put("step", step);
        tools.forEach(data.putArray("tools")::add);
        return data;
    }

    private ObjectNode toolData(AgentToolbox.Outcome o, JsonNode modelArguments, int step, boolean readOnly) {
        ObjectNode data = objectMapper.createObjectNode();
        data.put("step", step);
        data.put("kind", o.kind().name());
        data.put("readOnly", readOnly);
        data.set("modelArguments", modelArguments);
        if (o.sentArguments() != null) {
            // The JSON-RPC 2.0 request the agent sent to Node-7
            ObjectNode request = data.putObject("request");
            request.put("jsonrpc", "2.0");
            request.put("method", "tools/call");
            request.putObject("params").put("name", o.tool()).set("arguments", o.sentArguments());
        }
        if (o.result() != null) {
            if (o.result().isArray()) data.put("rows", o.result().size());
            data.set("result", preview(o.result(), data));
        }
        if (o.key() != null) data.put("key", o.key());
        if (o.detail() != null) data.put("detail", o.detail());
        return data;
    }

    /** The result as the console shows it: whole if small, otherwise the first rows. */
    private JsonNode preview(JsonNode result, ObjectNode data) {
        if (result.toString().length() <= MAX_PREVIEW_CHARS) return result;
        data.put("truncated", true);
        if (!result.isArray()) return TextNode.valueOf(result.toString().substring(0, MAX_PREVIEW_CHARS) + "…");
        ArrayNode rows = objectMapper.createArrayNode();
        int size = 2;
        for (JsonNode row : result) {
            size += row.toString().length() + 1;
            if (size > MAX_PREVIEW_CHARS) break;
            rows.add(row);
        }
        return rows;
    }

    private static String summary(AgentToolbox.Outcome o) {
        return switch (o.kind()) {
            case READ -> o.tool() + " → " + (o.result() != null && o.result().isArray()
                    ? o.result().size() + (o.result().size() == 1 ? " row" : " rows") : "result");
            case PROPOSED -> "filed " + o.key() + " → " + o.result().path("status").asText("?")
                    + " " + o.result().path("proposalId").asText("");
            case ALREADY_PROPOSED -> o.key() + " was already proposed in this conversation";
            case BLOCKED -> "guardrail blocked " + o.key() + ": " + o.detail();
            case ERROR -> o.tool() + " failed: " + o.detail();
        };
    }

    private static long millisSince(long startNanos) {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000);
    }

    // ------------------------------------------------------------------ conversation state

    private static final class Conversation {
        final String id;
        final String owner;
        // What the model sees (without the system prompt); only the running turn touches it
        final ArrayNode history;
        final Map<String, Set<String>> evidence = new HashMap<>();
        final Set<String> proposedKeys = new HashSet<>();
        Instant evidenceAt;
        volatile String phase = "idle";
        volatile String activeTool;

        private final List<Event> events = new ArrayList<>();
        private int nextSeq = 1;
        private boolean busy;
        private Instant lastActive = Instant.now();

        Conversation(String id, String owner, ArrayNode history) {
            this.id = id;
            this.owner = owner;
            this.history = history;
        }

        synchronized Event add(String type, String text, String tool, JsonNode data, Long millis) {
            Event event = new Event(nextSeq++, type, Instant.now(), text, tool, data, millis);
            events.add(event);
            if (events.size() > MAX_EVENTS) {
                events.subList(0, events.size() - MAX_EVENTS).clear();
            }
            lastActive = Instant.now();
            return event;
        }

        synchronized List<Event> after(int seq) {
            return events.stream().filter(e -> e.seq() > seq).toList();
        }

        synchronized boolean tryStart() {
            if (busy) return false;
            busy = true;
            lastActive = Instant.now();
            return true;
        }

        synchronized void finish() {
            busy = false;
            phase = "idle";
            activeTool = null;
            lastActive = Instant.now();
        }

        synchronized boolean isBusy() {
            return busy;
        }

        synchronized Instant lastActive() {
            return lastActive;
        }

        synchronized boolean idleSince(Instant cutoff) {
            return !busy && lastActive.isBefore(cutoff);
        }

        void setPhase(String phase, String tool) {
            this.activeTool = tool;
            this.phase = phase;
        }
    }
}
