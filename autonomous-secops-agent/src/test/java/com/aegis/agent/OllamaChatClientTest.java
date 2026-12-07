package com.aegis.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Ollama's own 5xx errors (e.g. a briefly overloaded runner) get one more try; client errors do not. */
class OllamaChatClientTest {

    private final ObjectMapper om = new ObjectMapper();
    private final AtomicInteger requests = new AtomicInteger();
    private HttpServer ollama;

    @AfterEach
    void stopOllama() {
        if (ollama != null) ollama.stop(0);
    }

    /** A fake Ollama that answers with these statuses in turn (the last one repeats). */
    private OllamaChatClient ollamaAnswering(List<Integer> statuses) throws IOException {
        ollama = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        ollama.createContext("/api/chat", exchange -> {
            int n = requests.getAndIncrement();
            int status = statuses.get(Math.min(n, statuses.size() - 1));
            String body = status == 200
                    ? "{\"message\":{\"role\":\"assistant\",\"content\":\"ok\"}}"
                    : "{\"error\":\"runner unavailable\"}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        ollama.start();
        return new OllamaChatClient(om, "http://localhost:" + ollama.getAddress().getPort(), "test-model", false, 10, "5m");
    }

    @Test
    void aServerErrorIsTriedOnceMore() throws Exception {
        OllamaChatClient client = ollamaAnswering(List.of(500, 200));

        JsonNode reply = client.chat(om.createArrayNode(), om.createArrayNode());

        assertEquals("ok", reply.path("content").asText());
        assertEquals(2, requests.get());
    }

    @Test
    void aSecondServerErrorIsReported() throws Exception {
        OllamaChatClient client = ollamaAnswering(List.of(500));

        assertThrows(OllamaChatClient.LlmException.class, () -> client.chat(om.createArrayNode(), om.createArrayNode()));
        assertEquals(2, requests.get());
    }

    @Test
    void aMissingModelIsNotRetried() throws Exception {
        OllamaChatClient client = ollamaAnswering(List.of(404));

        OllamaChatClient.LlmException e = assertThrows(OllamaChatClient.LlmException.class,
                () -> client.chat(om.createArrayNode(), om.createArrayNode()));
        assertTrue(e.getMessage().contains("(404)"));
        assertEquals(1, requests.get());
    }
}
