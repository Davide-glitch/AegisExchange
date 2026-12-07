package com.aegis.ingestion;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Who may trade, and as whom: the userId always comes from the verified token. */
@WebMvcTest(OrderIngestionController.class)
@Import(IngestionSecurityConfig.class)
class OrderAuthorizationTest {

    private static final String ORDER = "{\"ticker\":\"AAPL\",\"side\":\"BUY\",\"price\":185.00,\"quantity\":10}";

    @Autowired MockMvc mvc;
    @MockitoBean KafkaTemplate<String, Object> kafkaTemplate;
    @MockitoBean EnforcementCacheService enforcementCache;
    @MockitoBean JwtDecoder jwtDecoder;

    private static JwtRequestPostProcessor as(String subject, String role) {
        return jwt().jwt(j -> j.subject(subject)).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    @BeforeEach
    void exchangeIsOpen() {
        when(enforcementCache.isReady()).thenReturn(true);
        when(enforcementCache.checkRateLimitAllowed(anyString())).thenReturn(true);
        // The broker confirms every record
        when(kafkaTemplate.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(null));
    }

    @Test
    void anonymousOrdersAreRejected() throws Exception {
        mvc.perform(post("/api/orders").contentType(APPLICATION_JSON).content(ORDER))
                .andExpect(status().isUnauthorized());
        verify(kafkaTemplate, never()).send(anyString(), anyString(), any());
    }

    @Test
    void officersAndTheAiCannotTrade() throws Exception {
        mvc.perform(post("/api/orders").with(as("officer", "OFFICER")).contentType(APPLICATION_JSON).content(ORDER))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/orders").with(as("secops-agent", "AGENT")).contentType(APPLICATION_JSON).content(ORDER))
                .andExpect(status().isForbidden());
        verify(kafkaTemplate, never()).send(anyString(), anyString(), any());
    }

    @Test
    void aTraderTradesAsThemselves() throws Exception {
        mvc.perform(post("/api/orders").with(as("trader-1", "TRADER")).contentType(APPLICATION_JSON).content(ORDER))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("ACCEPTED_FOR_VALIDATION"));
        // Kafka key = the token's subject
        verify(kafkaTemplate).send(anyString(), eq("trader-1"), any());
    }

    @Test
    void aTraderCannotTradeOnSomeoneElsesAccount() throws Exception {
        String impersonation = "{\"userId\":\"trader-2\",\"ticker\":\"AAPL\",\"side\":\"BUY\",\"price\":185.00,\"quantity\":10}";
        mvc.perform(post("/api/orders").with(as("trader-1", "TRADER")).contentType(APPLICATION_JSON).content(impersonation))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("Forbidden: trader-1 may not place orders for trader-2"));
        verify(kafkaTemplate, never()).send(anyString(), anyString(), any());
    }

    @Test
    void aFrozenTraderWithAValidTokenIsStillRefused() throws Exception {
        when(enforcementCache.isAccountFrozen("spoofer-bot")).thenReturn(true);
        mvc.perform(post("/api/orders").with(as("spoofer-bot", "TRADER")).contentType(APPLICATION_JSON).content(ORDER))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("Account is frozen by SecOps Enforcement: spoofer-bot"));
    }

    @Test
    void unknownTickersAreRejected() throws Exception {
        mvc.perform(post("/api/orders").with(as("trader-1", "TRADER")).contentType(APPLICATION_JSON)
                        .content("{\"ticker\":\"XYZ\",\"side\":\"BUY\",\"price\":1.00,\"quantity\":1}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cancellingSomeoneElsesOrderIsForbidden() throws Exception {
        mvc.perform(delete("/api/orders/ord-1").param("ticker", "AAPL").param("userId", "trader-2")
                        .with(as("trader-1", "TRADER")))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/orders/ord-1").param("ticker", "AAPL").with(as("trader-1", "TRADER")))
                .andExpect(status().isAccepted());
        verify(kafkaTemplate).send(anyString(), eq("trader-1"), any());
    }

    @Test
    void whenTheEventBusIsDownTheOrderIsRefusedNotSilentlyLost() throws Exception {
        when(kafkaTemplate.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker unreachable")));
        mvc.perform(post("/api/orders").with(as("trader-1", "TRADER")).contentType(APPLICATION_JSON).content(ORDER))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.startsWith("Event bus unavailable")));
    }
}
