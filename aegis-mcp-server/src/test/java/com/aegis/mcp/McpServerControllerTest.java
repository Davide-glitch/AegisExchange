package com.aegis.mcp;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(McpServerController.class)
class McpServerControllerTest {

    @Autowired MockMvc mvc;
    @MockitoBean McpToolRegistry tools;

    @Test
    void initializeNegotiatesTheClientsProtocolVersion() throws Exception {
        mvc.perform(post("/mcp").contentType(APPLICATION_JSON).content(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.protocolVersion").value("2025-03-26"))
                .andExpect(jsonPath("$.result.capabilities.tools").exists());
    }

    @Test
    void notificationsAreAcceptedWithoutBody() throws Exception {
        mvc.perform(post("/mcp").contentType(APPLICATION_JSON).content(
                        "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"))
                .andExpect(status().isAccepted());
    }

    @Test
    void unknownMethodIsAJsonRpcError() throws Exception {
        mvc.perform(post("/mcp").contentType(APPLICATION_JSON).content(
                        "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"resources/list\"}"))
                .andExpect(jsonPath("$.error.code").value(-32601))
                .andExpect(jsonPath("$.id").value(7));
    }

    @Test
    void foreignBrowserOriginIsRejected() throws Exception {
        mvc.perform(post("/mcp").contentType(APPLICATION_JSON).header("Origin", "http://evil.example")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void getIsNotAllowed() throws Exception {
        mvc.perform(get("/mcp")).andExpect(status().isMethodNotAllowed());
    }
}
