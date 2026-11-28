package com.aegis.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * HTTP client for the API gateway (Node-0) and the SecOps agent (Node-8). Never throws on HTTP
 * error statuses: the status and body are returned so the dashboard can show e.g. a 403 for a
 * frozen account.
 */
@Component
public class GatewayClient {

    public record Response(int status, String body) {
        public boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private final RestClient restClient;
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
        this.objectMapper = objectMapper;
        this.gatewayUrl = gatewayUrl;
        this.agentUrl = agentUrl;
    }

    public Response submitOrder(String userId, String ticker, String side, BigDecimal price, int quantity) {
        return send(HttpMethod.POST, gatewayUrl + "/api/orders", Map.of(
                "userId", userId,
                "ticker", ticker,
                "side", side,
                "price", price,
                "quantity", quantity));
    }

    public Response cancelOrder(String orderId, String userId, String ticker) {
        return send(HttpMethod.DELETE, gatewayUrl + "/api/orders/" + orderId + "?userId=" + userId + "&ticker=" + ticker, null);
    }

    public Response gateway(HttpMethod method, String path) {
        return send(method, gatewayUrl + path, null);
    }

    public Response post(String path, Object jsonBody) {
        return send(HttpMethod.POST, gatewayUrl + path, jsonBody);
    }

    public Response agent(HttpMethod method, String path) {
        return send(method, agentUrl + path, null);
    }

    private Response send(HttpMethod method, String url, Object jsonBody) {
        try {
            RestClient.RequestBodySpec spec = restClient.method(method).uri(url);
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

    private String errorJson(String message) {
        try {
            return objectMapper.writeValueAsString(Map.of("error", String.valueOf(message)));
        } catch (JsonProcessingException e) {
            return "{\"error\":\"unavailable\"}";
        }
    }
}
