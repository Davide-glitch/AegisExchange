package com.aegis.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;

/**
 * Ollama /api/chat client with tool calling. The model receives the MCP tools as function
 * definitions and answers either with text or with tool_calls for the agent to execute.
 */
@Component
public class OllamaChatClient {

    public static class LlmException extends RuntimeException {
        public LlmException(String message) {
            super(message);
        }
    }

    private static final long RETRY_PAUSE_MS = 1_500;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String chatUrl;
    private final String model;
    private final boolean think;
    private final String keepAlive;

    public OllamaChatClient(ObjectMapper objectMapper,
                            @Value("${llm.base-url:http://localhost:11434}") String baseUrl,
                            @Value("${llm.model:qwen3:8b}") String model,
                            @Value("${llm.think:false}") boolean think,
                            @Value("${llm.timeout-seconds:120}") int timeoutSeconds,
                            @Value("${llm.keep-alive:5m}") String keepAlive) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        // Buffered so the request carries Content-Length (see LlmJustifier)
        this.restClient = RestClient.builder()
                .requestFactory(new BufferingClientHttpRequestFactory(requestFactory))
                .build();
        this.objectMapper = objectMapper;
        this.chatUrl = baseUrl + "/api/chat";
        this.model = model;
        this.think = think;
        this.keepAlive = keepAlive;
    }

    public String model() {
        return model;
    }

    /** A server-side error of Ollama (5xx) that usually goes away on its own, e.g. a briefly overloaded runner. */
    static class TransientLlmException extends LlmException {
        TransientLlmException(String message) {
            super(message);
        }
    }

    /**
     * Sends the conversation and returns the assistant message ({role, content, tool_calls?}).
     * A 5xx answer from Ollama is tried once more after a short pause.
     *
     * @throws LlmException if Ollama is unreachable, the model is missing, or it cannot use tools
     */
    public JsonNode chat(ArrayNode messages, ArrayNode tools) {
        try {
            return send(messages, tools);
        } catch (TransientLlmException e) {
            try {
                Thread.sleep(RETRY_PAUSE_MS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw e;
            }
            return send(messages, tools);
        }
    }

    private JsonNode send(ArrayNode messages, ArrayNode tools) {
        ObjectNode request = objectMapper.createObjectNode();
        request.put("model", model);
        request.set("messages", messages);
        request.set("tools", tools);
        request.put("stream", false);
        request.put("think", think);
        request.put("keep_alive", keepAlive);
        // Deterministic decisions; a small context window keeps an 8B model fast on a laptop GPU
        request.putObject("options").put("temperature", 0).put("num_ctx", 8192);
        try {
            // Read the raw body: if Ollama answers with something other than JSON (e.g. while it is
            // still loading the model under memory pressure) the error shows what it actually said
            String body = restClient.post()
                    .uri(chatUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(String.class);
            JsonNode response;
            try {
                response = objectMapper.readTree(body == null ? "" : body);
            } catch (Exception parseError) {
                String preview = body == null || body.isBlank() ? "<empty>" : body.substring(0, Math.min(200, body.length()));
                throw new LlmException(model + " returned a non-JSON response: " + preview);
            }
            if (response == null || !response.has("message")) {
                throw new LlmException("Unexpected response from " + model + ": " + response);
            }
            return response.get("message");
        } catch (RestClientResponseException e) {
            // e.g. 404 "model not found", 400 "does not support tools", 500 runner overloaded
            String message = model + " at " + chatUrl + " failed (" + e.getStatusCode().value() + "): "
                    + e.getResponseBodyAsString();
            throw e.getStatusCode().is5xxServerError() ? new TransientLlmException(message) : new LlmException(message);
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmException("Ollama at " + chatUrl + " unreachable: " + e.getMessage());
        }
    }
}
