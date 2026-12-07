package com.aegis.mcp;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Model Context Protocol server (Node-7) using the Streamable HTTP transport: every JSON-RPC 2.0
 * message is POSTed to /mcp and answered with a single application/json response. The server is
 * stateless (no Mcp-Session-Id) and does not offer a server-initiated SSE stream, so GET /mcp
 * returns 405 as the specification allows.
 *
 * Any MCP client can connect, e.g. MCP Inspector or Claude Code:
 * {@code claude mcp add --transport http aegis http://localhost:8090/mcp}
 */
@Slf4j
@Tag(name = "MCP", description = "Model Context Protocol endpoint and its tool catalogue (roles AGENT and OFFICER)")
@RestController
public class McpServerController {

    static final String LATEST_PROTOCOL_VERSION = "2025-06-18";
    static final List<String> SUPPORTED_PROTOCOL_VERSIONS = List.of("2025-06-18", "2025-03-26", "2024-11-05");

    // JSON-RPC 2.0 error codes
    private static final int PARSE_ERROR = -32700;
    private static final int INVALID_REQUEST = -32600;
    private static final int METHOD_NOT_FOUND = -32601;
    private static final int INVALID_PARAMS = -32602;
    private static final int INTERNAL_ERROR = -32603;

    private final McpToolRegistry tools;
    private final ObjectMapper objectMapper;
    private final Set<String> allowedOrigins;

    public McpServerController(McpToolRegistry tools, ObjectMapper objectMapper,
                               @Value("${mcp.allowed-origins:http://localhost,http://127.0.0.1}") String allowedOrigins) {
        this.tools = tools;
        this.objectMapper = objectMapper;
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }

    @Operation(summary = "MCP endpoint (JSON-RPC 2.0, Streamable HTTP)",
            description = "Roles: AGENT, OFFICER. One JSON-RPC 2.0 message per POST: initialize, tools/list, "
                    + "tools/call, ping (protocol 2025-06-18). The protocol is specified by MCP "
                    + "(modelcontextprotocol.io), not by this document.")
    @PostMapping(path = "/mcp", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> handle(@RequestBody JsonNode message,
                                           @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin) {
        if (origin != null && !isAllowedOrigin(origin)) {
            log.warn("Rejected MCP request from origin {}", origin);
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(error(null, INVALID_REQUEST, "Origin not allowed"));
        }
        if (!message.isObject() || !"2.0".equals(message.path("jsonrpc").asText())) {
            return ResponseEntity.ok(error(null, INVALID_REQUEST, "Expected a single JSON-RPC 2.0 message object"));
        }

        JsonNode id = message.get("id");
        String method = message.path("method").asText(null);
        if (method == null) {
            // A JSON-RPC response from the client (we never send requests): acknowledge it
            return ResponseEntity.accepted().build();
        }
        if (id == null || id.isNull()) {
            // Notification (e.g. notifications/initialized): no response body
            return ResponseEntity.accepted().build();
        }

        JsonNode params = message.path("params");
        try {
            JsonNode result = switch (method) {
                case "initialize" -> initialize(params);
                case "ping" -> objectMapper.createObjectNode();
                case "tools/list" -> objectMapper.valueToTree(Map.of("tools", tools.describeTools()));
                case "tools/call" -> callTool(params);
                default -> null;
            };
            if (result == null) {
                return ResponseEntity.ok(error(id, METHOD_NOT_FOUND, "Method not found: " + method));
            }
            ObjectNode response = objectMapper.createObjectNode();
            response.put("jsonrpc", "2.0");
            response.set("id", id);
            response.set("result", result);
            return ResponseEntity.ok(response);
        } catch (McpToolRegistry.UnknownToolException | IllegalArgumentException e) {
            return ResponseEntity.ok(error(id, INVALID_PARAMS, e.getMessage()));
        } catch (Exception e) {
            log.error("MCP method {} failed", method, e);
            return ResponseEntity.ok(error(id, INTERNAL_ERROR, "Internal error: " + e.getMessage()));
        }
    }

    @Operation(summary = "No server-initiated stream",
            description = "Always 405: this server answers each POST with JSON and offers no SSE stream.")
    @GetMapping("/mcp")
    public ResponseEntity<Void> noServerStream() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST").build();
    }

    /** Plain-HTTP convenience for humans (not part of MCP): the tool catalogue. */
    @Operation(summary = "Tool catalogue",
            description = "Roles: AGENT, OFFICER. The 5 tools with their JSON Schemas, as tools/list returns them.")
    @GetMapping("/tools")
    public List<Map<String, Object>> listToolsForHumans() {
        return tools.describeTools();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<JsonNode> onUnreadableBody() {
        return ResponseEntity.badRequest().body(error(null, PARSE_ERROR, "Parse error"));
    }

    private JsonNode initialize(JsonNode params) {
        String requested = params.path("protocolVersion").asText("");
        String negotiated = SUPPORTED_PROTOCOL_VERSIONS.contains(requested) ? requested : LATEST_PROTOCOL_VERSION;
        log.info("MCP initialize from {} (protocol {})", params.path("clientInfo").path("name").asText("unknown"), negotiated);
        return objectMapper.valueToTree(Map.of(
                "protocolVersion", negotiated,
                "capabilities", Map.of("tools", Map.of("listChanged", false)),
                "serverInfo", Map.of(
                        "name", "aegis-mcp-server",
                        "title", "AegisExchange SecOps MCP Server",
                        "version", "1.0.0"),
                "instructions", "Exchange surveillance tools. Use the get_* tools to find spoofing, wash trading "
                        + "and order flooding, list_proposals to see what is already pending or enforced, then "
                        + "propose_enforcement to file a PENDING proposal for human approval."
        ));
    }

    private JsonNode callTool(JsonNode params) throws JsonProcessingException {
        String name = params.path("name").asText(null);
        if (name == null) {
            throw new IllegalArgumentException("tools/call requires params.name");
        }
        log.info("MCP tools/call {} {}", name, params.path("arguments"));

        String text;
        boolean isError = false;
        try {
            text = objectMapper.writeValueAsString(tools.call(name, params.get("arguments")));
        } catch (McpToolRegistry.ToolExecutionException e) {
            // Tool failures are results the model can see and react to, not protocol errors
            text = e.getMessage();
            isError = true;
        }
        return objectMapper.valueToTree(Map.of(
                "content", List.of(Map.of("type", "text", "text", text)),
                "isError", isError
        ));
    }

    private boolean isAllowedOrigin(String origin) {
        try {
            URI uri = URI.create(origin);
            return uri.getScheme() != null && uri.getHost() != null
                    && allowedOrigins.contains(uri.getScheme() + "://" + uri.getHost());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private ObjectNode error(JsonNode id, int code, String message) {
        ObjectNode response = objectMapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        if (id == null) {
            response.putNull("id");
        } else {
            response.set("id", id);
        }
        ObjectNode err = response.putObject("error");
        err.put("code", code);
        err.put("message", message);
        return response;
    }
}
