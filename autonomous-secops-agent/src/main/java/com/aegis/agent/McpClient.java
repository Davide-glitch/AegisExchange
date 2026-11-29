package com.aegis.agent;

import com.aegis.security.ServiceTokenClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Minimal Model Context Protocol client (Streamable HTTP transport, JSON responses) used to talk
 * to the AegisExchange MCP server (Node-7). Every tool the agent uses goes through MCP; the agent
 * never calls surveillance or governance directly.
 *
 * <p>Every request carries the agent's own access token ({@code secops-agent}, role AGENT): the
 * agent can read surveillance and file PENDING proposals, but its token cannot approve anything.
 */
@Component
public class McpClient {

    public static class McpException extends RuntimeException {
        public McpException(String message) {
            super(message);
        }
    }

    private static final String PROTOCOL_VERSION = "2025-06-18";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ServiceTokenClient identity;
    private final String endpoint;
    private final AtomicLong nextId = new AtomicLong(1);

    public McpClient(ObjectMapper objectMapper, ServiceTokenClient identity,
                     @Value("${mcp.server-url:http://localhost:8090}") String serverUrl) {
        this.identity = identity;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(Duration.ofSeconds(20));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
        this.objectMapper = objectMapper;
        this.endpoint = serverUrl + "/mcp";
    }

    /** MCP handshake: initialize request followed by the initialized notification. */
    public JsonNode initialize() {
        JsonNode result = request("initialize", Map.of(
                "protocolVersion", PROTOCOL_VERSION,
                "capabilities", Map.of(),
                "clientInfo", Map.of("name", "autonomous-secops-agent", "version", "1.0.0")));
        post(Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
        return result;
    }

    /** tools/list: the tool descriptors (name, description, inputSchema) the server offers. */
    public JsonNode listTools() {
        return request("tools/list", Map.of()).path("tools");
    }

    /**
     * Calls a tool and returns its JSON output (the tool's text content parsed as JSON).
     *
     * @throws McpException if the server is unreachable, returns a JSON-RPC error, or the tool reports isError
     */
    public JsonNode callTool(String name, Map<String, Object> arguments) {
        JsonNode result = request("tools/call", Map.of("name", name, "arguments", arguments));
        String text = result.path("content").path(0).path("text").asText("");
        if (result.path("isError").asBoolean(false)) {
            throw new McpException("Tool " + name + " failed: " + text);
        }
        try {
            return objectMapper.readTree(text);
        } catch (Exception e) {
            throw new McpException("Tool " + name + " returned non-JSON output: " + text);
        }
    }

    private JsonNode request(String method, Map<String, Object> params) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", "2.0");
        message.put("id", nextId.getAndIncrement());
        message.put("method", method);
        message.put("params", params);

        JsonNode response = post(message);
        if (response == null) {
            throw new McpException("Empty response to " + method);
        }
        if (response.has("error")) {
            throw new McpException(method + " failed: " + response.path("error").path("message").asText());
        }
        return response.path("result");
    }

    private JsonNode post(Map<String, Object> message) {
        try {
            try {
                return send(message);
            } catch (HttpClientErrorException.Unauthorized e) {
                // Token no longer accepted (e.g. a new cluster): sign in again and retry once
                identity.invalidate();
                return send(message);
            }
        } catch (IllegalStateException e) {
            throw new McpException("Agent cannot authenticate: " + e.getMessage());
        } catch (HttpClientErrorException.Forbidden e) {
            throw new McpException("MCP server refused the agent's token: " + e.getResponseBodyAsString());
        } catch (Exception e) {
            throw new McpException("MCP server " + endpoint + " unreachable: " + e.getMessage());
        }
    }

    private JsonNode send(Map<String, Object> message) {
        return restClient.post()
                .uri(endpoint)
                .header(HttpHeaders.AUTHORIZATION, identity.authorizationHeader())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .header("MCP-Protocol-Version", PROTOCOL_VERSION)
                .body(message)
                .retrieve()
                .body(JsonNode.class);
    }
}
