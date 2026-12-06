package com.aegis.mcp;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@OpenAPIDefinition(info = @Info(title = "AegisExchange - MCP server (Node-7)", version = "1.0.0",
        description = "Model Context Protocol server (JSON-RPC 2.0 over Streamable HTTP, POST /mcp) with 4 SecOps tools: 3 read surveillance, propose_enforcement files a PENDING proposal. The MCP protocol itself is specified by MCP, not OpenAPI."))
@SpringBootApplication
public class AegisMcpServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(AegisMcpServerApplication.class, args);
    }
}
