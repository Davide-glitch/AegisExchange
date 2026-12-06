package com.aegis.enforcement;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@OpenAPIDefinition(info = @Info(title = "AegisExchange - Governance (Node-6)", version = "1.0.0",
        description = "Human-in-the-loop enforcement: the AI files PENDING proposals, only a compliance officer approves them, and an approval is published to the enforcement-events topic that every ingestion and matching node applies."))
@SpringBootApplication
public class EnforcementGovernanceApplication {
    public static void main(String[] args) {
        SpringApplication.run(EnforcementGovernanceApplication.class, args);
    }
}
