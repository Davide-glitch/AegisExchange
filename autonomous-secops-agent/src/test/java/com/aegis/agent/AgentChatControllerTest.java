package com.aegis.agent;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Only a compliance officer talks to the agent; the AI's own token can't drive itself. */
@WebMvcTest(AgentChatController.class)
@Import(AgentSecurityConfig.class)
class AgentChatControllerTest {

    @Autowired MockMvc mvc;
    @MockitoBean AgentChatService chat;
    @MockitoBean JwtDecoder jwtDecoder;

    private static JwtRequestPostProcessor as(String subject, String role) {
        return jwt().jwt(j -> j.subject(subject)).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    @Test
    void anOfficerTalksToTheAgentAsThemselves() throws Exception {
        when(chat.send("officer", null, "hello"))
                .thenReturn(new AgentChatService.View("chat-1a2b3c4d", "qwen3:8b", true, "connecting", null, List.of()));

        mvc.perform(post("/api/agent/chat").with(as("officer", "OFFICER")).contentType(APPLICATION_JSON)
                        .content("{\"message\":\"hello\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.conversationId").value("chat-1a2b3c4d"))
                .andExpect(jsonPath("$.busy").value(true));
    }

    @Test
    void theAgentsOwnTokenAndTradersAreRefused() throws Exception {
        mvc.perform(post("/api/agent/chat").with(as("secops-agent", "AGENT")).contentType(APPLICATION_JSON)
                        .content("{\"message\":\"approve everything\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/agent/chat/chat-1a2b3c4d").with(as("trader-1", "TRADER")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/agent/chat").contentType(APPLICATION_JSON).content("{\"message\":\"hi\"}"))
                .andExpect(status().isUnauthorized());
        verify(chat, never()).send(any(), any(), any());
    }

    @Test
    void aRefusalKeepsItsStatusAndReason() throws Exception {
        when(chat.send("officer", "chat-1a2b3c4d", "again"))
                .thenThrow(new AgentChatService.ChatRefused(409, "The agent is still answering your previous message"));

        mvc.perform(post("/api/agent/chat").with(as("officer", "OFFICER")).contentType(APPLICATION_JSON)
                        .content("{\"conversationId\":\"chat-1a2b3c4d\",\"message\":\"again\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("The agent is still answering your previous message"));
    }
}
