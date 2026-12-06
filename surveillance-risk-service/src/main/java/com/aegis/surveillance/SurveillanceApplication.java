package com.aegis.surveillance;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@OpenAPIDefinition(info = @Info(title = "AegisExchange - Surveillance replica (Node-5)", version = "1.0.0",
        description = "Event-sourced read replica (H2) that detects market abuse: spoofing (cancel-to-fill ratio), wash-trade rings (pairs trading with each other) and order floods (orders per second)."))
@SpringBootApplication
public class SurveillanceApplication {
    public static void main(String[] args) {
        SpringApplication.run(SurveillanceApplication.class, args);
    }
}
