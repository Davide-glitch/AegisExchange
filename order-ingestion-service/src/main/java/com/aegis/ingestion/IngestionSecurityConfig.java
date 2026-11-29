package com.aegis.ingestion;

import com.aegis.security.AegisRoles;
import com.aegis.security.AegisSecurity;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Only traders place and cancel orders, and only for themselves: the controller takes the userId
 * from the verified token, never from the request. Officers and the AI agent cannot trade.
 */
@Configuration
public class IngestionSecurityConfig {

    @Bean
    SecurityFilterChain ingestionSecurity(HttpSecurity http) throws Exception {
        AegisSecurity.resourceServer(http).authorizeHttpRequests(a -> a
                .requestMatchers(AegisSecurity.PUBLIC_PATHS).permitAll()
                .requestMatchers("/api/orders", "/api/orders/**").hasRole(AegisRoles.TRADER)
                .anyRequest().denyAll());
        return http.build();
    }
}
