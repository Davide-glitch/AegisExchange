package com.aegis.matching.pipeline;

import com.aegis.security.AegisSecurity;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

import static com.aegis.security.AegisRoles.AGENT;
import static com.aegis.security.AegisRoles.OFFICER;

/** The matching nodes only take orders from Kafka; their one HTTP endpoint is the officer's status view. */
@Configuration
public class MatchingSecurityConfig {

    @Bean
    SecurityFilterChain matchingSecurity(HttpSecurity http) throws Exception {
        AegisSecurity.resourceServer(http).authorizeHttpRequests(a -> a
                .requestMatchers("/error").permitAll()
                .requestMatchers("/api/matching/**").hasAnyRole(OFFICER, AGENT)
                .anyRequest().denyAll());
        return http.build();
    }
}
