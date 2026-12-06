package com.aegis.client;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@OpenAPIDefinition(info = @Info(title = "AegisExchange - Console backend (Node-9)", version = "1.0.0",
        description = "Backend-for-frontend of the web console: sign-in with an HttpOnly session cookie, the compliance console (officers), the trading desk (traders), the bot simulator and the cluster monitor. Forwards to the gateway with the signed-in user's own token."))
@SpringBootApplication
public class AegisClientSuiteApplication {
    public static void main(String[] args) {
        SpringApplication.run(AegisClientSuiteApplication.class, args);
    }
}
