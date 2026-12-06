package com.aegis.matching.pipeline;

import com.aegis.security.AegisSecurity;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

import static com.aegis.security.AegisRoles.AGENT;
import static com.aegis.security.AegisRoles.OFFICER;

/**
 * The matching nodes only take orders from Kafka; their one HTTP endpoint is the status view for
 * officers and the SecOps plane. Its OpenAPI document and Swagger UI are public, like on every node.
 */
@Configuration
public class MatchingSecurityConfig {

    @Bean
    SecurityFilterChain matchingSecurity(HttpSecurity http) throws Exception {
        AegisSecurity.resourceServer(http).authorizeHttpRequests(a -> a
                .requestMatchers(AegisSecurity.PUBLIC_PATHS).permitAll()
                .requestMatchers("/api/matching/**").hasAnyRole(OFFICER, AGENT)
                .anyRequest().denyAll());
        return http.build();
    }
}
