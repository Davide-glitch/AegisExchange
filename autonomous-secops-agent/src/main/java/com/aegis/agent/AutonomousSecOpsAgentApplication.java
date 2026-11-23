package com.aegis.agent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AutonomousSecOpsAgentApplication {
    public static void main(String[] args) {
        SpringApplication.run(AutonomousSecOpsAgentApplication.class, args);
    }
}
