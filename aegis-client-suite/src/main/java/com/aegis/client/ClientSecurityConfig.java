package com.aegis.client;

import com.aegis.security.AegisSecurity;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;

import java.util.Set;

import static com.aegis.security.AegisRoles.OFFICER;
import static com.aegis.security.AegisRoles.TRADER;

/**
 * Node-9 verifies the session cookie's token itself (role checks before anything is forwarded),
 * and every node behind the gateway verifies it again.
 *   officer: the compliance console (simulator, surveillance, AI proposals, approvals)
 *   trader:  the trading desk (own orders and wallet)
 */
@Configuration
public class ClientSecurityConfig {

    private static final Set<String> SIGN_IN_PATHS = Set.of("/dashboard/login", "/dashboard/register", "/dashboard/logout");

    @Bean
    SecurityFilterChain dashboardSecurity(HttpSecurity http) throws Exception {
        AegisSecurity.resourceServer(http, ClientSecurityConfig::sessionCookie).authorizeHttpRequests(a -> a
                .requestMatchers(HttpMethod.GET, "/", "/index.html", "/favicon.ico").permitAll()
                .requestMatchers(AegisSecurity.PUBLIC_PATHS).permitAll()
                .requestMatchers(HttpMethod.POST, SIGN_IN_PATHS.toArray(String[]::new)).permitAll()
                .requestMatchers(HttpMethod.GET, "/dashboard/quotes").permitAll()
                .requestMatchers(HttpMethod.GET, "/dashboard/session", "/dashboard/cluster").authenticated()
                .requestMatchers("/dashboard/me/**").hasRole(TRADER)
                .requestMatchers("/dashboard/**", "/simulator/**").hasRole(OFFICER)
                .anyRequest().denyAll());
        return http.build();
    }

    /**
     * Reads the token from the HttpOnly session cookie, only for the dashboard's API calls: the
     * page itself and the sign-in calls must work even with an expired cookie.
     */
    private static String sessionCookie(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (!(path.startsWith("/dashboard/") || path.startsWith("/simulator/")) || SIGN_IN_PATHS.contains(path)) {
            return null;
        }
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie c : cookies) {
            if (SessionController.COOKIE.equals(c.getName()) && c.getValue() != null && !c.getValue().isBlank()) {
                return c.getValue();
            }
        }
        return null;
    }
}
