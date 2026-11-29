package com.aegis.agent;

import com.aegis.security.AegisRoles;
import com.aegis.security.AegisSecurity;
import com.aegis.security.ServiceTokenClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/** Only a compliance officer can trigger an audit or read the agent's last report. */
@Configuration
public class AgentSecurityConfig {

    @Bean
    SecurityFilterChain agentSecurity(HttpSecurity http) throws Exception {
        AegisSecurity.resourceServer(http).authorizeHttpRequests(a -> a
                .requestMatchers(AegisSecurity.PUBLIC_PATHS).permitAll()
                .requestMatchers("/api/agent/**").hasRole(AegisRoles.OFFICER)
                .anyRequest().denyAll());
        return http.build();
    }

    /** The agent's own machine identity for talking to the MCP server. */
    @Bean
    ServiceTokenClient agentIdentity(@Value("${aegis.security.auth-url}") String authUrl,
                                     @Value("${aegis.security.client-id}") String clientId,
                                     @Value("${aegis.security.client-secret}") String clientSecret) {
        return new ServiceTokenClient(authUrl, clientId, clientSecret);
    }
}
