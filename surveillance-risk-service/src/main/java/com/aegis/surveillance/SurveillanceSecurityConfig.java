package com.aegis.surveillance;

import com.aegis.security.AegisSecurity;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

import static com.aegis.security.AegisRoles.AGENT;
import static com.aegis.security.AegisRoles.OFFICER;

/** Surveillance data is for compliance officers and the SecOps plane (MCP server) only, never traders. */
@Configuration
public class SurveillanceSecurityConfig {

    @Bean
    SecurityFilterChain surveillanceSecurity(HttpSecurity http) throws Exception {
        AegisSecurity.resourceServer(http).authorizeHttpRequests(a -> a
                .requestMatchers(AegisSecurity.PUBLIC_PATHS).permitAll()
                .requestMatchers("/api/surveillance/**").hasAnyRole(OFFICER, AGENT)
                .anyRequest().denyAll());
        return http.build();
    }
}
