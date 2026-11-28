package com.aegis.agent;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Asks an Ollama model for a one-sentence justification of a proposed sanction. The LLM only
 * writes the explanation; which sanction to propose is decided by the agent's rules, and a
 * human still has to approve it.
 */
@Slf4j
@Component
public class LlmJustifier {

    private static final int MAX_LENGTH = 600;
    // Reasoning models (deepseek-r1, qwen3, ...) prepend their chain of thought in <think> tags
    private static final Pattern THINK_BLOCK = Pattern.compile("(?s)<think>.*?</think>");

    private final RestClient restClient;
    private final boolean enabled;
    private final String apiUrl;
    private final String model;
    private final boolean think;
    private final String keepAlive;

    public LlmJustifier(@Value("${llm.enabled:true}") boolean enabled,
                        @Value("${llm.base-url:http://localhost:11434}") String baseUrl,
                        @Value("${llm.model:qwen3:8b}") String model,
                        @Value("${llm.think:false}") boolean think,
                        @Value("${llm.timeout-seconds:120}") int timeoutSeconds,
                        @Value("${llm.keep-alive:30s}") String keepAlive) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        // Buffer the (small) request so it carries Content-Length: Spring 6.1+ otherwise streams it
        // chunked, which some LLM servers and proxies do not accept
        this.restClient = RestClient.builder()
                .requestFactory(new BufferingClientHttpRequestFactory(requestFactory))
                .build();
        this.enabled = enabled;
        this.apiUrl = baseUrl + "/api/generate";
        this.model = model;
        this.think = think;
        this.keepAlive = keepAlive;
    }

    public String justify(String evidence, String action) {
        String fallback = "[SecOps rules] " + evidence + " -> proposed " + action + ".";
        if (!enabled) {
            return fallback;
        }
        String prompt = "You are an autonomous surveillance auditor at a stock exchange. "
                + "Write exactly one concise sentence justifying the enforcement action " + action
                + " for this evidence: " + evidence
                + ". Do not use markdown, lists or quotes.";
        try {
            JsonNode response = restClient.post()
                    .uri(apiUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "model", model,
                            "prompt", prompt,
                            "stream", false,
                            "think", think,
                            "keep_alive", keepAlive,
                            "options", Map.of("temperature", 0.2)))
                    .retrieve()
                    .body(JsonNode.class);
            String text = response == null ? "" : clean(response.path("response").asText(""));
            if (!text.isEmpty()) {
                return "[AI " + model + "] " + text;
            }
            log.warn("LLM {} returned an empty response; using rule-based justification", model);
        } catch (Exception e) {
            log.warn("LLM {} at {} unavailable ({}); using rule-based justification", model, apiUrl, e.getMessage());
        }
        return fallback;
    }

    private static String clean(String raw) {
        String text = THINK_BLOCK.matcher(raw).replaceAll("").replaceAll("\\s+", " ").trim();
        return text.length() <= MAX_LENGTH ? text : text.substring(0, MAX_LENGTH - 3) + "...";
    }
}
