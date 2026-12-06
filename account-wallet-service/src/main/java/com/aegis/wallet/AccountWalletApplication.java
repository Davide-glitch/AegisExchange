package com.aegis.wallet;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@OpenAPIDefinition(info = @Info(title = "AegisExchange - Wallet ledger and identity provider (Node-2)", version = "1.0.0",
        description = "Single source of truth: the only service that writes the PostgreSQL ledger (cash, shares, orders), with pessimistic locks and a transactional outbox. Also the identity provider: sign-in, BCrypt credentials and RS256 access tokens that every other node verifies with its public key."))
@SpringBootApplication
@EnableScheduling
public class AccountWalletApplication {
    public static void main(String[] args) {
        SpringApplication.run(AccountWalletApplication.class, args);
    }
}
