package com.aegis.mcp;

import com.aegis.security.AegisSecurity;
import com.aegis.security.ServiceTokenClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

import static com.aegis.security.AegisRoles.AGENT;
import static com.aegis.security.AegisRoles.OFFICER;

/**
 * MCP clients send {@code Authorization: Bearer <token>} with every request (MCP authorization
 * for HTTP transports). The AI agent and compliance officers may use the tools; traders may not.
 */
@Configuration
public class McpSecurityConfig {

    @Bean
    SecurityFilterChain mcpSecurity(HttpSecurity http) throws Exception {
        AegisSecurity.resourceServer(http).authorizeHttpRequests(a -> a
                .requestMatchers(AegisSecurity.PUBLIC_PATHS).permitAll()
                .requestMatchers("/mcp", "/tools").hasAnyRole(AGENT, OFFICER)
                .anyRequest().denyAll());
        return http.build();
    }

    /** The MCP server's own identity for calling surveillance (Node-5) and governance (Node-6). */
    @Bean
    ServiceTokenClient mcpServiceIdentity(@Value("${aegis.security.auth-url}") String authUrl,
                                          @Value("${aegis.security.client-id}") String clientId,
                                          @Value("${aegis.security.client-secret}") String clientSecret) {
        return new ServiceTokenClient(authUrl, clientId, clientSecret);
    }
}
