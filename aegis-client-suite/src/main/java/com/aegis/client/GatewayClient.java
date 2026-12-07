package com.aegis.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * HTTP client for the API gateway (Node-0), the SecOps agent (Node-8) and the matching nodes'
 * status endpoints. Every call carries the access token of whoever it is made for: the signed-in
 * user, or a simulator bot. Never throws on HTTP error statuses: the status and body are returned
 * so the dashboard can show e.g. a 403 for a frozen account.
 */
@Component
public class GatewayClient {

    public record Response(int status, String body) {
        public boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private final RestClient restClient;
    private final RestClient probeClient;
    private final ObjectMapper objectMapper;
    private final String gatewayUrl;
    private final String agentUrl;

    public GatewayClient(ObjectMapper objectMapper,
                         @Value("${gateway.url:http://localhost:8080}") String gatewayUrl,
                         @Value("${agent.url:http://localhost:8091}") String agentUrl) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        // An agent audit runs a multi-step LLM tool-calling loop, so allow it plenty of time
        requestFactory.setReadTimeout(Duration.ofSeconds(300));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();

        SimpleClientHttpRequestFactory probeFactory = new SimpleClientHttpRequestFactory();
        probeFactory.setConnectTimeout(Duration.ofMillis(800));
        probeFactory.setReadTimeout(Duration.ofSeconds(2));
        this.probeClient = RestClient.builder().requestFactory(probeFactory).build();

        this.objectMapper = objectMapper;
        this.gatewayUrl = gatewayUrl;
        this.agentUrl = agentUrl;
    }

    /** A gateway call; {@code token} may be null for public endpoints (quotes, sign-in). */
    public Response gateway(HttpMethod method, String path, Object jsonBody, String token) {
        return send(restClient, method, gatewayUrl + path, jsonBody, token);
    }

    public Response agent(HttpMethod method, String path, String token) {
        return send(restClient, method, agentUrl + path, null, token);
    }

    /** An agent call with a JSON body (the officer's chat messages). */
    public Response agent(HttpMethod method, String path, Object jsonBody, String token) {
        return send(restClient, method, agentUrl + path, jsonBody, token);
    }

    /** A short-timeout GET straight to a node (e.g. a matching node's status). */
    public Response probe(String url, String token) {
        return send(probeClient, HttpMethod.GET, url, null, token);
    }

    private Response send(RestClient client, HttpMethod method, String url, Object jsonBody, String token) {
        try {
            RestClient.RequestBodySpec spec = client.method(method).uri(url);
            if (token != null) {
                spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            }
            if (jsonBody != null) {
                spec.contentType(MediaType.APPLICATION_JSON).body(jsonBody);
            }
            return spec.exchange((request, response) -> new Response(
                    response.getStatusCode().value(),
                    StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return new Response(502, errorJson("Unreachable: " + e.getMessage()));
        }
    }

    public String errorJson(String message) {
        try {
            return objectMapper.writeValueAsString(Map.of("error", String.valueOf(message)));
        } catch (JsonProcessingException e) {
            return "{\"error\":\"unavailable\"}";
        }
    }
}
