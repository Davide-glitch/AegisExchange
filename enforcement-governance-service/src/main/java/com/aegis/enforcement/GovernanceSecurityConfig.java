package com.aegis.enforcement;

import com.aegis.security.AegisSecurity;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

import static com.aegis.security.AegisRoles.AGENT;
import static com.aegis.security.AegisRoles.OFFICER;

/**
 * Human-in-the-loop, enforced cryptographically: the AI side (AGENT tokens) may list and file
 * proposals, but only a compliance officer's token can approve one. Lifting a sanction is
 * officer-only too (checked in the controller).
 */
@Configuration
public class GovernanceSecurityConfig {

    @Bean
    SecurityFilterChain governanceSecurity(HttpSecurity http) throws Exception {
        AegisSecurity.resourceServer(http).authorizeHttpRequests(a -> a
                .requestMatchers(AegisSecurity.PUBLIC_PATHS).permitAll()
                .requestMatchers(HttpMethod.POST, "/proposals/*/approve").hasRole(OFFICER)
                .requestMatchers(HttpMethod.GET, "/proposals").hasAnyRole(OFFICER, AGENT)
                .requestMatchers(HttpMethod.POST, "/proposals").hasAnyRole(OFFICER, AGENT)
                .anyRequest().denyAll());
        return http.build();
    }
}
