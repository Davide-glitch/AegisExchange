package com.aegis.ingestion;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@OpenAPIDefinition(info = @Info(title = "AegisExchange - Order ingestion (Node-1A / Node-1B)", version = "1.0.0",
        description = "Edge of the exchange: validates limit orders, applies sanctions and rate limits from the enforcement-events cache, and publishes accepted orders to Redpanda. Two instances behind the Nginx gateway (round-robin with failover)."))
@SpringBootApplication
public class OrderIngestionApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrderIngestionApplication.class, args);
    }
}
