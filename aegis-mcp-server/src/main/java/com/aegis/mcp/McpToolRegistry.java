package com.aegis.mcp;

import com.aegis.security.ServiceTokenClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The five AegisExchange SecOps tools exposed over MCP. The three get_* tools query the
 * surveillance replica (Node-5); list_proposals reads the governance queue and
 * propose_enforcement files a PENDING proposal with governance (Node-6).
 * No tool can enforce anything directly: approval stays with a human operator.
 *
 * <p>Downstream calls use the MCP server's own identity ({@code mcp-server}, role AGENT), never
 * the caller's token: passing a client's token through to other APIs is an anti-pattern the MCP
 * security guidelines forbid. The caller is recorded in the proposal's audit trail instead.
 */
@Component
public class McpToolRegistry {

    /** A tool failure that is reported to the model as an MCP tool result with isError=true. */
    public static class ToolExecutionException extends RuntimeException {
        public ToolExecutionException(String message) {
            super(message);
        }
    }

    /** Requested tool does not exist: reported as a JSON-RPC "invalid params" error. */
    public static class UnknownToolException extends RuntimeException {
        public UnknownToolException(String name) {
            super("Unknown tool: " + name);
        }
    }

    private static final String SURVEILLANCE = "Surveillance service (Node-5)";
    private static final String GOVERNANCE = "Governance service (Node-6)";
    private static final int MAX_PROPOSALS_LISTED = 15;
    private static final int MAX_REASON_CHARS = 160;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ServiceTokenClient identity;
    private final String surveillanceUrl;
    private final String enforcementUrl;

    public McpToolRegistry(ObjectMapper objectMapper, ServiceTokenClient identity,
                           @Value("${surveillance.url:http://localhost:8088}") String surveillanceUrl,
                           @Value("${enforcement.url:http://localhost:8089}") String enforcementUrl) {
        this.identity = identity;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(Duration.ofSeconds(10));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
        this.objectMapper = objectMapper;
        this.surveillanceUrl = surveillanceUrl;
        this.enforcementUrl = enforcementUrl;
    }

    /** Tool descriptors for tools/list, including JSON Schemas for the arguments. */
    public List<Map<String, Object>> describeTools() {
        return List.of(
                tool("get_spoofing_suspects",
                        "Spoofing Suspects",
                        "List traders whose cancel-to-fill ratio is at least min_ratio and who cancelled at least 3 orders "
                                + "(placing and cancelling orders without intent to trade).",
                        Map.of("min_ratio", Map.of("type", "number", "default", 2.0,
                                "description", "Minimum cancelled/filled ratio")),
                        List.of(), true),
                tool("get_wash_trade_rings",
                        "Wash-Trade Rings",
                        "List trader pairs that repeatedly traded with each other on the same ticker "
                                + "(self-dealing that fakes volume).",
                        Map.of("min_trades", Map.of("type", "integer", "default", 3,
                                "description", "Minimum number of trades between the pair")),
                        List.of(), true),
                tool("get_order_velocity_anomalies",
                        "Order Velocity Anomalies",
                        "List traders whose peak order rate reached min_velocity orders per second (order flooding).",
                        Map.of("min_velocity", Map.of("type", "integer", "default", 10,
                                "description", "Minimum peak orders per second")),
                        List.of(), true),
                tool("list_proposals",
                        "Enforcement Proposals",
                        "List the enforcement proposals, newest first: action, target, status (PENDING, APPROVED, "
                                + "LIFTED), who proposed it and which officer approved it.",
                        Map.of(), List.of(), true),
                tool("propose_enforcement",
                        "Propose Enforcement",
                        "File a PENDING enforcement proposal with the governance service. It has no effect until a "
                                + "human operator approves it. Re-proposing the same target and action returns the existing proposal.",
                        Map.of(
                                "targetId", Map.of("type", "string",
                                        "description", "userId for FREEZE_ACCOUNT/THROTTLE_TRADER, ticker for HALT_TICKER"),
                                "actionType", Map.of("type", "string",
                                        "enum", List.of("FREEZE_ACCOUNT", "THROTTLE_TRADER", "HALT_TICKER")),
                                "reason", Map.of("type", "string",
                                        "description", "One-sentence justification shown to the operator")),
                        List.of("targetId", "actionType", "reason"), false)
        );
    }

    /** Runs a tool and returns its JSON result. */
    public JsonNode call(String name, JsonNode args) {
        JsonNode a = (args == null || args.isNull()) ? objectMapper.createObjectNode() : args;
        return switch (name) {
            case "get_spoofing_suspects" -> get(surveillanceUrl + "/api/surveillance/spoofing?minRatio="
                    + number(a, "min_ratio", 2.0), SURVEILLANCE);
            case "get_wash_trade_rings" -> get(surveillanceUrl + "/api/surveillance/wash-rings?minCrossTrades="
                    + integer(a, "min_trades", 3), SURVEILLANCE);
            case "get_order_velocity_anomalies" -> get(surveillanceUrl + "/api/surveillance/velocity?minVelocity="
                    + integer(a, "min_velocity", 10), SURVEILLANCE);
            case "list_proposals" -> compactProposals(get(enforcementUrl + "/proposals", GOVERNANCE));
            case "propose_enforcement" -> propose(a);
            default -> throw new UnknownToolException(name);
        };
    }

    /** The newest proposals with short reasons: enough for the model, small enough for its context. */
    private JsonNode compactProposals(JsonNode proposals) {
        ArrayNode rows = objectMapper.createArrayNode();
        if (proposals == null || !proposals.isArray()) {
            return rows;
        }
        for (JsonNode p : proposals) {
            if (rows.size() == MAX_PROPOSALS_LISTED) break;
            ObjectNode row = rows.addObject();
            for (String field : List.of("proposalId", "actionType", "targetId", "status", "proposedBy", "approvedBy", "createdAt")) {
                if (p.hasNonNull(field)) row.set(field, p.get(field));
            }
            String reason = p.path("reason").asText("");
            row.put("reason", reason.length() <= MAX_REASON_CHARS ? reason : reason.substring(0, MAX_REASON_CHARS - 3) + "...");
        }
        return rows;
    }

    private JsonNode propose(JsonNode a) {
        Map<String, String> body = new LinkedHashMap<>();
        for (String field : List.of("targetId", "actionType", "reason")) {
            JsonNode value = a.get(field);
            if (value == null || !value.isTextual() || value.asText().isBlank()) {
                throw new ToolExecutionException("Missing required string argument: " + field);
            }
            body.put(field, value.asText());
        }
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        if (caller != null) {
            body.put("requestedBy", caller.getName());
        }
        try {
            return withToken(authorization -> restClient.post()
                    .uri(enforcementUrl + "/proposals")
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class));
        } catch (IllegalStateException e) {
            throw new ToolExecutionException("MCP server cannot authenticate: " + e.getMessage());
        } catch (RestClientResponseException e) {
            throw new ToolExecutionException("Governance service rejected the proposal ("
                    + e.getStatusCode().value() + "): " + e.getResponseBodyAsString());
        } catch (Exception e) {
            throw new ToolExecutionException("Governance service (Node-6) unavailable: " + e.getMessage());
        }
    }

    private JsonNode get(String url, String service) {
        try {
            return withToken(authorization -> restClient.get().uri(url)
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .retrieve()
                    .body(JsonNode.class));
        } catch (IllegalStateException e) {
            throw new ToolExecutionException("MCP server cannot authenticate: " + e.getMessage());
        } catch (Exception e) {
            throw new ToolExecutionException(service + " unavailable: " + e.getMessage());
        }
    }

    /** Runs the call with the MCP server's token; after a 401 signs in again and retries once. */
    private JsonNode withToken(Function<String, JsonNode> call) {
        try {
            return call.apply(identity.authorizationHeader());
        } catch (HttpClientErrorException.Unauthorized e) {
            identity.invalidate();
            return call.apply(identity.authorizationHeader());
        }
    }

    private static double number(JsonNode args, String field, double fallback) {
        JsonNode v = args.get(field);
        if (v == null || v.isNull()) return fallback;
        if (v.isNumber()) return v.asDouble();
        try {
            return Double.parseDouble(v.asText());
        } catch (NumberFormatException e) {
            throw new ToolExecutionException(field + " must be a number");
        }
    }

    private static int integer(JsonNode args, String field, int fallback) {
        JsonNode v = args.get(field);
        if (v == null || v.isNull()) return fallback;
        if (v.isNumber()) return v.asInt();
        try {
            return Integer.parseInt(v.asText());
        } catch (NumberFormatException e) {
            throw new ToolExecutionException(field + " must be an integer");
        }
    }

    private static Map<String, Object> tool(String name, String title, String description,
                                            Map<String, Object> properties, List<String> required,
                                            boolean readOnly) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);

        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("title", title);
        tool.put("description", description);
        tool.put("inputSchema", schema);
        tool.put("annotations", Map.of("readOnlyHint", readOnly, "openWorldHint", false));
        return tool;
    }
}
