package com.aegis.mcp;

import com.aegis.security.ServiceTokenClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class McpToolRegistryTest {

    private final ObjectMapper om = new ObjectMapper();
    private final ServiceTokenClient identity = mock(ServiceTokenClient.class);
    private HttpServer governance;

    @AfterEach
    void stopGovernance() {
        if (governance != null) governance.stop(0);
    }

    @Test
    void offersFourReadToolsAndOneThatProposes() {
        McpToolRegistry registry = new McpToolRegistry(om, identity, "http://localhost:1", "http://localhost:1");

        List<Map<String, Object>> tools = registry.describeTools();

        assertEquals(List.of("get_spoofing_suspects", "get_wash_trade_rings", "get_order_velocity_anomalies",
                "list_proposals", "propose_enforcement"), tools.stream().map(t -> t.get("name")).toList());
        // Only propose_enforcement changes anything, and even that only files a PENDING proposal
        assertEquals(List.of(true, true, true, true, false), tools.stream()
                .map(t -> ((Map<?, ?>) t.get("annotations")).get("readOnlyHint")).toList());
    }

    @Test
    void listProposalsKeepsTheNewestFifteenWithShortReasons() throws Exception {
        StringBuilder body = new StringBuilder("[");
        for (int i = 0; i < 20; i++) {
            body.append(i == 0 ? "" : ",").append("{\"proposalId\":\"prop-").append(i)
                    .append("\",\"actionType\":\"FREEZE_ACCOUNT\",\"targetId\":\"spoofer-bot\",\"status\":\"PENDING\",")
                    .append("\"proposedBy\":\"secops-agent via mcp-server\",\"approvedBy\":null,")
                    .append("\"reason\":\"").append("x".repeat(400)).append("\"}");
        }
        body.append(']');
        governance = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        governance.createContext("/proposals", exchange -> {
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        governance.start();
        when(identity.authorizationHeader()).thenReturn("Bearer test-token");
        McpToolRegistry registry = new McpToolRegistry(om, identity, "http://localhost:1",
                "http://localhost:" + governance.getAddress().getPort());

        JsonNode rows = registry.call("list_proposals", null);

        assertEquals(15, rows.size());
        assertEquals("prop-0", rows.get(0).path("proposalId").asText());
        assertEquals(160, rows.get(0).path("reason").asText().length());
        assertFalse(rows.get(0).has("approvedBy"), "null fields are left out");
    }

    @Test
    void anUnreachableGovernanceServiceIsAToolErrorTheModelCanRead() {
        when(identity.authorizationHeader()).thenReturn("Bearer test-token");
        McpToolRegistry registry = new McpToolRegistry(om, identity, "http://localhost:1", "http://localhost:1");

        McpToolRegistry.ToolExecutionException e = assertThrows(McpToolRegistry.ToolExecutionException.class,
                () -> registry.call("list_proposals", null));
        assertTrue(e.getMessage().startsWith("Governance service (Node-6) unavailable"));
    }
}
