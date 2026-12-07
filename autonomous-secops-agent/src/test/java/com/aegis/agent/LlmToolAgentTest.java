package com.aegis.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LlmToolAgentTest {

    private final ObjectMapper om = new ObjectMapper();
    private final McpClient mcp = mock(McpClient.class);
    private final OllamaChatClient llm = mock(OllamaChatClient.class);
    private final LlmToolAgent agent = new LlmToolAgent(mcp, llm, new AgentToolbox(mcp, om, 2.0, 3, 10), om, 8);

    private JsonNode json(String s) throws Exception {
        return om.readTree(s);
    }

    private void givenToolsAndSpoofer() throws Exception {
        when(llm.model()).thenReturn("test-model");
        when(mcp.listTools()).thenReturn(json("""
                [{"name":"get_spoofing_suspects","description":"d","inputSchema":{},"annotations":{"readOnlyHint":true}},
                 {"name":"propose_enforcement","description":"d","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":false}}]"""));
        when(mcp.callTool(eq("get_spoofing_suspects"), anyMap())).thenReturn(json("[{\"userId\":\"spoofer-bot\"}]"));
    }

    private JsonNode call(String name, String args) throws Exception {
        return json("{\"role\":\"assistant\",\"tool_calls\":[{\"function\":{\"name\":\"" + name + "\",\"arguments\":" + args + "}}]}");
    }

    @Test
    void rejectsProposalsForTargetsWithoutEvidence() throws Exception {
        givenToolsAndSpoofer();
        when(llm.chat(any(), any()))
                .thenReturn(call("get_spoofing_suspects", "{}"))
                .thenReturn(call("propose_enforcement", "{\"targetId\":\"trader-1\",\"actionType\":\"FREEZE_ACCOUNT\",\"reason\":\"x\"}"))
                .thenReturn(json("{\"role\":\"assistant\",\"content\":\"done\"}"));

        LlmToolAgent.Result result = agent.runAudit(new HashSet<>());

        assertTrue(result.proposalsFiled().isEmpty());
        assertTrue(result.proposalsRejected().get(0).startsWith("FREEZE_ACCOUNT:trader-1"));
        verify(mcp, never()).callTool(eq("propose_enforcement"), anyMap());
    }

    @Test
    void filesProposalForEvidencedTargetOnce() throws Exception {
        givenToolsAndSpoofer();
        when(mcp.callTool(eq("propose_enforcement"), anyMap())).thenReturn(json("{\"proposalId\":\"p1\"}"));
        when(llm.chat(any(), any()))
                .thenReturn(call("get_spoofing_suspects", "{}"))
                .thenReturn(call("propose_enforcement", "{\"targetId\":\"spoofer-bot\",\"actionType\":\"FREEZE_ACCOUNT\",\"reason\":\"ratio 5\"}"))
                .thenReturn(json("{\"role\":\"assistant\",\"content\":\"done\"}"));
        Set<String> proposed = new HashSet<>();

        LlmToolAgent.Result result = agent.runAudit(proposed);

        assertEquals(List.of("FREEZE_ACCOUNT:spoofer-bot"), result.proposalsFiled());
        assertTrue(proposed.contains("FREEZE_ACCOUNT:spoofer-bot"));
    }

    @Test
    void readToolsAlwaysUsePolicyThresholds() throws Exception {
        givenToolsAndSpoofer();
        when(llm.chat(any(), any()))
                .thenReturn(call("get_spoofing_suspects", "{\"min_ratio\":0.75}"))   // model invents a threshold
                .thenReturn(json("{\"role\":\"assistant\",\"content\":\"done\"}"));

        agent.runAudit(new HashSet<>());

        verify(mcp).callTool(eq("get_spoofing_suspects"), argThat(m -> Double.valueOf(2.0).equals(m.get("min_ratio"))));
    }
}
