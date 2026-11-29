package com.aegis.enforcement;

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

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Human-in-the-loop, enforced by token roles: the AI proposes, only an officer approves. */
@WebMvcTest(EnforcementController.class)
@Import(GovernanceSecurityConfig.class)
class GovernanceAuthorizationTest {

    @Autowired MockMvc mvc;
    @MockitoBean ProposalRepository proposalRepo;
    @MockitoBean KafkaTemplate<String, Object> kafkaTemplate;
    @MockitoBean JwtDecoder jwtDecoder;

    private static JwtRequestPostProcessor as(String subject, String role) {
        return jwt().jwt(j -> j.subject(subject)).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private static ProposalEntity pending() {
        return new ProposalEntity("prop-1", "spoofer-bot", "FREEZE_ACCOUNT", "evidence", "PENDING",
                Instant.now(), null, "secops-agent via mcp-server", null);
    }

    @Test
    void theAiCannotApproveItsOwnProposals() throws Exception {
        mvc.perform(post("/proposals/prop-1/approve").with(as("secops-agent", "AGENT")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("Forbidden: secops-agent (AGENT) may not POST /proposals/prop-1/approve"));
        verify(kafkaTemplate, never()).send(anyString(), anyString(), any());
    }

    @Test
    void tradersCannotSeeProposals() throws Exception {
        mvc.perform(get("/proposals").with(as("trader-1", "TRADER"))).andExpect(status().isForbidden());
        mvc.perform(get("/proposals")).andExpect(status().isUnauthorized());
    }

    @Test
    void anOfficerApprovesAndIsRecorded() throws Exception {
        when(proposalRepo.findById("prop-1")).thenReturn(Optional.of(pending()));
        when(proposalRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(kafkaTemplate.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(null));

        mvc.perform(post("/proposals/prop-1/approve").with(as("officer", "OFFICER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.approvedBy").value("officer"))
                .andExpect(jsonPath("$.proposedBy").value("secops-agent via mcp-server"));
        verify(kafkaTemplate).send(anyString(), anyString(), any());
    }

    @Test
    void theMcpServerFilesProposalsOnBehalfOfTheAgent() throws Exception {
        when(proposalRepo.findFirstByTargetIdAndActionTypeOrderByCreatedAtDesc(anyString(), anyString()))
                .thenReturn(Optional.empty());
        when(proposalRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        mvc.perform(post("/proposals").with(as("mcp-server", "AGENT")).contentType(APPLICATION_JSON)
                        .content("{\"targetId\":\"spoofer-bot\",\"actionType\":\"FREEZE_ACCOUNT\","
                                + "\"reason\":\"cancel/fill 5.0\",\"requestedBy\":\"secops-agent\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.proposedBy").value("secops-agent via mcp-server"));
    }

    @Test
    void onlyAnOfficerCanLiftASanction() throws Exception {
        mvc.perform(post("/proposals").with(as("mcp-server", "AGENT")).contentType(APPLICATION_JSON)
                        .content("{\"targetId\":\"spoofer-bot\",\"actionType\":\"UNFREEZE_ACCOUNT\",\"reason\":\"x\"}"))
                .andExpect(status().isForbidden());

        when(proposalRepo.findFirstByTargetIdAndActionTypeOrderByCreatedAtDesc(anyString(), anyString()))
                .thenReturn(Optional.empty());
        when(proposalRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        mvc.perform(post("/proposals").with(as("officer", "OFFICER")).contentType(APPLICATION_JSON)
                        .content("{\"targetId\":\"spoofer-bot\",\"actionType\":\"UNFREEZE_ACCOUNT\",\"reason\":\"x\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.proposedBy").value("officer"));
    }

    @Test
    void theAgentCanListProposals() throws Exception {
        when(proposalRepo.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(pending()));
        mvc.perform(get("/proposals").with(as("mcp-server", "AGENT")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].proposalId").value("prop-1"));
    }
}
