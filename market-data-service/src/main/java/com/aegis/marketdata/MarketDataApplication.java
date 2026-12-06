package com.aegis.marketdata;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@OpenAPIDefinition(info = @Info(title = "AegisExchange - Market data replica (Node-4)", version = "1.0.0",
        description = "Event-sourced read replica (H2): quotes, best bid and ask and volume built only from the order-accepted and execution-events topics. Public: no token needed."))
@SpringBootApplication
public class MarketDataApplication {
    public static void main(String[] args) {
        SpringApplication.run(MarketDataApplication.class, args);
    }
}
