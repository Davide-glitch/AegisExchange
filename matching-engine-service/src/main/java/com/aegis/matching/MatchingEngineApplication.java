package com.aegis.matching;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@OpenAPIDefinition(info = @Info(title = "AegisExchange - Matching engine (Node-3A / 3B / 3C)", version = "1.0.0",
        description = "Price-time-priority matching, one producer-consumer pipeline per stock. Orders arrive from Kafka (order-accepted, 3 partitions); a node that takes over a partition replays it to rebuild its order books (REBUILD), then matches LIVE. The only HTTP endpoint is the status view."))
@SpringBootApplication
public class MatchingEngineApplication {
    public static void main(String[] args) {
        SpringApplication.run(MatchingEngineApplication.class, args);
    }
}
