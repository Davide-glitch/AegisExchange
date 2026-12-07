package com.aegis.agent;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Tag(name = "AI agent chat", description = "The compliance officer talks with the agent (role OFFICER). Every step the "
        + "agent takes is returned as an event: the MCP handshake, what the model chose, each tools/call with its "
        + "arguments and result, and what the guardrails blocked.")
@RestController
@RequestMapping("/api/agent/chat")
@RequiredArgsConstructor
public class AgentChatController {

    @Schema(description = "A message from the officer")
    public record ChatRequest(
            @Schema(description = "Continue this conversation; leave it out to start a new one",
                    example = "chat-3f9a1c2e", nullable = true) String conversationId,
            @Schema(description = "The officer's message, at most 1000 characters",
                    example = "Is anyone spoofing right now?") String message) {}

    private final AgentChatService chat;

    @Operation(summary = "Send a message to the agent",
            description = "Role: OFFICER. Starts the agent's turn and answers at once (202) with the conversation id; "
                    + "poll GET /api/agent/chat/{id} for the steps and the answer (usually 3-15 s with qwen3:8b). "
                    + "The agent reaches the exchange only through the MCP server and can only file PENDING proposals. "
                    + "400 for an empty or too long message, 409 while it is still answering, 429 when it is busy "
                    + "with other conversations.")
    @PostMapping
    public ResponseEntity<AgentChatService.View> send(@RequestBody ChatRequest request, Authentication auth) {
        return ResponseEntity.accepted().body(chat.send(auth.getName(), request.conversationId(), request.message()));
    }

    @Operation(summary = "Read a conversation",
            description = "Role: OFFICER, own conversations only. The events after sequence number `after`, whether the "
                    + "agent is still working, and its current phase (connecting, thinking, calling a tool, idle).")
    @GetMapping("/{id}")
    public AgentChatService.View read(@PathVariable String id, @RequestParam(defaultValue = "0") int after,
                                      Authentication auth) {
        return chat.view(auth.getName(), id, after);
    }

    @Operation(summary = "Forget a conversation", description = "Role: OFFICER, own conversations only. Always 204.")
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> forget(@PathVariable String id, Authentication auth) {
        chat.forget(auth.getName(), id);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(AgentChatService.ChatRefused.class)
    public ResponseEntity<Map<String, String>> refused(AgentChatService.ChatRefused e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }
}
