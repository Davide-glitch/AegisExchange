package com.aegis.agent;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@OpenAPIDefinition(info = @Info(title = "AegisExchange - AI SecOps agent (Node-8)", version = "1.0.0",
        description = "Agentic component: every 60 s a local LLM (qwen3:8b via Ollama) chooses which MCP tools to call and proposes sanctions within code guardrails; falls back to fixed rules without the model. Humans approve every proposal."))
@SpringBootApplication
@EnableScheduling
public class AutonomousSecOpsAgentApplication {
    public static void main(String[] args) {
        SpringApplication.run(AutonomousSecOpsAgentApplication.class, args);
    }
}
