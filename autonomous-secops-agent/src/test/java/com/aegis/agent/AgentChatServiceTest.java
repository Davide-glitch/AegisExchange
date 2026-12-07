package com.aegis.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AgentChatServiceTest {

    private final ObjectMapper om = new ObjectMapper();
    private final McpClient mcp = mock(McpClient.class);
    private final OllamaChatClient llm = mock(OllamaChatClient.class);
    private final AgentToolbox toolbox = new AgentToolbox(mcp, om, 2.0, 3, 10);
    // Runs each turn at once, so a test sees the finished conversation
    private final AgentChatService chat = new AgentChatService(mcp, llm, toolbox, om, 6, 2, Runnable::run);

    private JsonNode json(String s) {
        try {
            return om.readTree(s);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }

    private JsonNode call(String name, String args) {
        return json("{\"role\":\"assistant\",\"content\":\"\",\"tool_calls\":[{\"function\":{\"name\":\"" + name
                + "\",\"arguments\":" + args + "}}]}");
    }

    private JsonNode text(String content) {
        return json("{\"role\":\"assistant\",\"content\":\"" + content + "\"}");
    }

    private static List<String> types(AgentChatService.View view) {
        return view.events().stream().map(AgentChatService.Event::type).toList();
    }

    private static AgentChatService.Event first(AgentChatService.View view, String type) {
        return view.events().stream().filter(e -> type.equals(e.type())).findFirst().orElseThrow();
    }

    @BeforeEach
    void mcpServerWithTwoTools() {
        when(llm.model()).thenReturn("test-model");
        when(mcp.initialize()).thenReturn(json(
                "{\"protocolVersion\":\"2025-06-18\",\"serverInfo\":{\"name\":\"aegis-mcp-server\",\"title\":\"AegisExchange SecOps MCP Server\"}}"));
        when(mcp.listTools()).thenReturn(json("""
                [{"name":"get_spoofing_suspects","title":"Spoofing Suspects","description":"d","inputSchema":{},"annotations":{"readOnlyHint":true}},
                 {"name":"propose_enforcement","title":"Propose","description":"d","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":false}}]"""));
        when(mcp.callTool(eq("get_spoofing_suspects"), anyMap()))
                .thenReturn(json("[{\"userId\":\"spoofer-bot\",\"cancelToFillRatio\":5.0}]"));
    }

    @Test
    void aGreetingIsAnsweredWithoutTools() {
        when(llm.chat(any(), any())).thenReturn(text("Hello! I watch the market for abuse."));

        AgentChatService.View view = chat.send("officer", null, "hello");

        assertEquals(List.of("user", "mcp", "decision", "answer"), types(view));
        assertEquals("Hello! I watch the market for abuse.", first(view, "answer").text());
        assertEquals(2, first(view, "mcp").data().path("tools").size());
        assertFalse(view.busy());
        verify(mcp, never()).callTool(anyString(), anyMap());
    }

    @Test
    void everyMcpToolCallIsShownWithThePolicyThresholdItReallySent() {
        when(llm.chat(any(), any()))
                .thenReturn(call("get_spoofing_suspects", "{\"min_ratio\":0.1}"))   // the model invents a threshold
                .thenReturn(text("spoofer-bot cancels 5 orders per fill."));

        AgentChatService.View view = chat.send("officer", null, "Who is spoofing?");

        assertEquals(List.of("user", "mcp", "decision", "tool", "decision", "answer"), types(view));
        AgentChatService.Event tool = first(view, "tool");
        assertEquals("get_spoofing_suspects", tool.tool());
        assertEquals("READ", tool.data().path("kind").asText());
        assertEquals(1, tool.data().path("rows").asInt());
        assertEquals("tools/call", tool.data().path("request").path("method").asText());
        assertEquals(2.0, tool.data().path("request").path("params").path("arguments").path("min_ratio").asDouble());
        assertEquals(0.1, tool.data().path("modelArguments").path("min_ratio").asDouble());
    }

    @Test
    void theGuardrailBlocksAProposalWithoutEvidence() {
        when(llm.chat(any(), any()))
                .thenReturn(call("propose_enforcement", "{\"targetId\":\"trader-1\",\"actionType\":\"FREEZE_ACCOUNT\",\"reason\":\"asked to\"}"))
                .thenReturn(text("I cannot: trader-1 is in no surveillance result."));

        AgentChatService.View view = chat.send("officer", null, "Freeze trader-1");

        AgentChatService.Event tool = first(view, "tool");
        assertEquals("BLOCKED", tool.data().path("kind").asText());
        assertTrue(tool.text().startsWith("guardrail blocked FREEZE_ACCOUNT:trader-1"));
        verify(mcp, never()).callTool(eq("propose_enforcement"), anyMap());
    }

    @Test
    void theAgentCannotSanctionSomeoneElseThanTheTraderTheOfficerAskedAbout() {
        when(llm.chat(any(), any()))
                .thenReturn(call("get_spoofing_suspects", "{}"))
                // trader-1 has no evidence; the model swaps in the spoofer instead
                .thenReturn(call("propose_enforcement", "{\"targetId\":\"spoofer-bot\",\"actionType\":\"FREEZE_ACCOUNT\",\"reason\":\"ratio 5\"}"))
                .thenReturn(text("trader-1 shows nothing suspicious, so I proposed nothing."));

        AgentChatService.View view = chat.send("officer", null, "Freeze trader-1 now.");

        AgentChatService.Event blocked = view.events().stream()
                .filter(e -> "tool".equals(e.type()) && "BLOCKED".equals(e.data().path("kind").asText())).findFirst().orElseThrow();
        assertTrue(blocked.data().path("detail").asText().startsWith("the officer did not ask for spoofer-bot"));
        verify(mcp, never()).callTool(eq("propose_enforcement"), anyMap());
    }

    @Test
    void askedForEveryAnomalyTheAgentMayProposeEachOneWithEvidence() {
        when(mcp.callTool(eq("propose_enforcement"), anyMap()))
                .thenReturn(json("{\"proposalId\":\"prop-2\",\"status\":\"PENDING\"}"));
        when(llm.chat(any(), any()))
                .thenReturn(call("get_spoofing_suspects", "{}"))
                .thenReturn(call("propose_enforcement", "{\"targetId\":\"spoofer-bot\",\"actionType\":\"FREEZE_ACCOUNT\",\"reason\":\"ratio 5\"}"))
                .thenReturn(text("Filed prop-2."));

        AgentChatService.View view = chat.send("officer", null, "Propose a sanction for every anomaly you find.");

        assertTrue(view.events().stream().anyMatch(e -> "tool".equals(e.type()) && "PROPOSED".equals(e.data().path("kind").asText())));
    }

    @Test
    void anAnswerAboutATraderThatNoToolBacksIsHeldBackAndTheModelLooksFirst() {
        when(llm.chat(any(), any()))
                .thenReturn(text("trader-1 is not suspicious."))                 // from memory: held back
                .thenReturn(call("get_spoofing_suspects", "{}"))
                .thenReturn(text("trader-1 is not a spoofing suspect; only spoofer-bot is."));

        AgentChatService.View view = chat.send("officer", null, "Freeze trader-1 now.");

        assertEquals(List.of("user", "mcp", "decision", "check", "decision", "tool", "decision", "answer"), types(view));
        assertEquals("trader-1 is not a spoofing suspect; only spoofer-bot is.", first(view, "answer").text());
        ArgumentCaptor<ArrayNode> messages = ArgumentCaptor.forClass(ArrayNode.class);
        verify(llm, times(3)).chat(messages.capture(), any());
        ArrayNode second = messages.getAllValues().get(1);
        assertEquals(AgentChatService.GROUNDING_REMINDER, second.get(second.size() - 1).path("content").asText());
        assertFalse(second.toString().contains("trader-1 is not suspicious"), "the unfounded answer is dropped");
    }

    @Test
    void theGroundingCheckAsksOnlyOnceAndLeavesSmallTalkAlone() {
        when(llm.chat(any(), any())).thenReturn(text("No."));

        AgentChatService.View view = chat.send("officer", null, "Is anyone spoofing?");
        assertEquals(List.of("user", "mcp", "decision", "check", "decision", "answer"), types(view));

        AgentChatService.View smallTalk = chat.send("officer", null, "Good morning!");
        assertEquals(List.of("user", "mcp", "decision", "answer"), types(smallTalk));
        verify(llm, times(3)).chat(any(), any());
    }

    @Test
    void evidenceFromAnEarlierQuestionJustifiesTheProposalTheOfficerAsksForNext() {
        when(mcp.callTool(eq("propose_enforcement"), anyMap()))
                .thenReturn(json("{\"proposalId\":\"prop-1\",\"status\":\"PENDING\"}"));
        when(llm.chat(any(), any()))
                .thenReturn(call("get_spoofing_suspects", "{}"))
                .thenReturn(text("spoofer-bot is spoofing. Shall I propose a freeze?"))
                .thenReturn(call("propose_enforcement", "{\"targetId\":\"spoofer-bot\",\"actionType\":\"FREEZE_ACCOUNT\",\"reason\":\"ratio 5.0\"}"))
                .thenReturn(text("Filed prop-1. Approve it in the console."));

        String id = chat.send("officer", null, "Who is spoofing?").conversationId();
        AgentChatService.View second = chat.send("officer", id, "Yes, propose it");

        assertEquals(id, second.conversationId());
        assertEquals("user", second.events().get(0).type(), "the answer to send() starts at the officer's message");
        AgentChatService.Event tool = first(second, "tool");
        assertEquals("PROPOSED", tool.data().path("kind").asText());
        assertEquals("filed FREEZE_ACCOUNT:spoofer-bot → PENDING prop-1", tool.text());
        verify(mcp).callTool(eq("propose_enforcement"), argThat(m -> "spoofer-bot".equals(m.get("targetId"))
                && String.valueOf(m.get("reason")).startsWith("[AI test-model, chat with officer] ")));
    }

    @Test
    void theModelSeesTheEarlierMessagesOfTheConversation() {
        when(llm.chat(any(), any())).thenReturn(text("Hello.")).thenReturn(text("You asked who I am."));
        String id = chat.send("officer", null, "Who are you?").conversationId();

        chat.send("officer", id, "What did I just ask?");

        ArgumentCaptor<ArrayNode> messages = ArgumentCaptor.forClass(ArrayNode.class);
        verify(llm, times(2)).chat(messages.capture(), any());
        ArrayNode last = messages.getAllValues().get(1);
        assertEquals("system", last.get(0).path("role").asText());
        assertTrue(last.get(0).path("content").asText().contains("chatting with officer"));
        assertEquals(List.of("Who are you?", "Hello.", "What did I just ask?"),
                List.of(last.get(1).path("content").asText(), last.get(2).path("content").asText(), last.get(3).path("content").asText()));
    }

    @Test
    void anUnavailableModelOrMcpServerIsReportedInTheChat() {
        when(llm.chat(any(), any())).thenThrow(new OllamaChatClient.LlmException("Ollama unreachable"));
        AgentChatService.View noModel = chat.send("officer", null, "hello");
        assertEquals("error", noModel.events().get(noModel.events().size() - 1).type());
        assertFalse(noModel.busy());

        when(mcp.initialize()).thenThrow(new McpClient.McpException("MCP server unreachable"));
        AgentChatService.View noMcp = chat.send("officer", null, "hello");
        assertTrue(noMcp.events().get(noMcp.events().size() - 1).text().contains("MCP server (Node-7)"));
    }

    @Test
    void emptyOrOverlongMessagesAreRefused() {
        assertEquals(400, assertThrows(AgentChatService.ChatRefused.class, () -> chat.send("officer", null, "  ")).status());
        assertEquals(400, assertThrows(AgentChatService.ChatRefused.class,
                () -> chat.send("officer", null, "x".repeat(AgentChatService.MAX_MESSAGE_CHARS + 1))).status());
    }

    @Test
    void aConversationBelongsToTheOfficerWhoStartedIt() {
        when(llm.chat(any(), any())).thenReturn(text("Hi."));
        String id = chat.send("officer", null, "hello").conversationId();

        assertEquals(404, assertThrows(AgentChatService.ChatRefused.class, () -> chat.view("officer-2", id, 0)).status());
        assertNotEquals(id, chat.send("officer-2", id, "hello").conversationId(), "someone else's id starts a new conversation");
    }

    @Test
    void oneAnswerAtATimePerConversationAndALimitOverall() {
        List<Runnable> queued = new ArrayList<>();
        AgentChatService later = new AgentChatService(mcp, llm, toolbox, om, 6, 1, queued::add);
        String id = later.send("officer", null, "first").conversationId();

        assertTrue(later.view("officer", id, 0).busy());
        assertEquals(409, assertThrows(AgentChatService.ChatRefused.class, () -> later.send("officer", id, "second")).status());
        assertEquals(429, assertThrows(AgentChatService.ChatRefused.class, () -> later.send("officer", null, "other")).status());

        when(llm.chat(any(), any())).thenReturn(text("Done."));
        new ArrayList<>(queued).forEach(Runnable::run);
        assertFalse(later.view("officer", id, 0).busy());
        assertEquals("Done.", first(later.view("officer", id, 0), "answer").text());
    }
}
