package com.aegis.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;

import java.io.IOException;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Settings every AegisExchange node shares. Each node declares its own access rules and calls
 * {@link #resourceServer(HttpSecurity)} for the rest:
 * <ul>
 *   <li>stateless: no HTTP session, every request carries {@code Authorization: Bearer <token>};</li>
 *   <li>CSRF protection off, because browsers never send these bearer tokens automatically;</li>
 *   <li>the token's {@code roles} claim becomes Spring roles, its {@code sub} the principal name;</li>
 *   <li>401 and 403 answers are JSON, like every other error of the APIs.</li>
 * </ul>
 */
public final class AegisSecurity {

    /** Swagger UI and Spring's error page stay reachable without a token. */
    public static final String[] PUBLIC_PATHS = {"/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**", "/error"};

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final BearerTokenAuthenticationEntryPoint BEARER_ENTRY_POINT = new BearerTokenAuthenticationEntryPoint();

    private AegisSecurity() {}

    public static HttpSecurity resourceServer(HttpSecurity http) throws Exception {
        return resourceServer(http, null);
    }

    /** Same as {@link #resourceServer(HttpSecurity)}, reading the token with a custom resolver (e.g. a cookie). */
    public static HttpSecurity resourceServer(HttpSecurity http, BearerTokenResolver tokenResolver) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(AegisSecurity::unauthorized)
                        .accessDeniedHandler(AegisSecurity::forbidden))
                .oauth2ResourceServer(o -> {
                    if (tokenResolver != null) {
                        o.bearerTokenResolver(tokenResolver);
                    }
                    o.jwt(j -> j.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                            .authenticationEntryPoint(AegisSecurity::unauthorized)
                            .accessDeniedHandler(AegisSecurity::forbidden);
                });
        return http;
    }

    /** Maps {@code roles: ["OFFICER"]} to the authority {@code ROLE_OFFICER}. */
    public static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName(AegisRoles.ROLES_CLAIM);
        roles.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);
        converter.setPrincipalClaimName("sub");
        return converter;
    }

    /**
     * Verifies RS256 tokens with the public keys Node-2 publishes at {@code jwksUrl}, checking the
     * signature, the expiry (60 s clock skew allowed) and that Node-2 issued them.
     */
    public static JwtDecoder remoteJwtDecoder(String jwksUrl) {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, new RemoteJwkSource(jwksUrl)));
        // Expiry and issuer are checked by Spring's validators below
        processor.setJWTClaimsSetVerifier((claims, context) -> { });
        NimbusJwtDecoder decoder = new NimbusJwtDecoder(processor);
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(AegisRoles.ISSUER));
        return decoder;
    }

    /** True if the authenticated caller has the given role (e.g. {@link AegisRoles#OFFICER}). */
    public static boolean hasRole(Authentication auth, String role) {
        if (auth == null) return false;
        String authority = "ROLE_" + role;
        for (GrantedAuthority a : auth.getAuthorities()) {
            if (authority.equals(a.getAuthority())) return true;
        }
        return false;
    }

    /** The caller's roles without the ROLE_ prefix, e.g. "AGENT". */
    public static String rolesOf(Authentication auth) {
        if (auth == null) return "anonymous";
        return auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(a -> a.startsWith("ROLE_"))
                .map(a -> a.substring(5))
                .collect(Collectors.joining(","));
    }

    private static void unauthorized(HttpServletRequest request, HttpServletResponse response,
                                     AuthenticationException ex) throws IOException {
        // Sets 401 and the WWW-Authenticate: Bearer header (RFC 6750)
        BEARER_ENTRY_POINT.commence(request, response, ex);
        String message = ex instanceof InvalidBearerTokenException
                ? "Invalid or expired access token: sign in again"
                : "Authentication required: send Authorization: Bearer <token> (POST /api/auth/login)";
        writeJson(response, message);
    }

    private static void forbidden(HttpServletRequest request, HttpServletResponse response,
                                  AccessDeniedException ex) throws IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String who = auth == null ? "anonymous" : auth.getName() + " (" + rolesOf(auth) + ")";
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        writeJson(response, "Forbidden: " + who + " may not " + request.getMethod() + " " + request.getRequestURI());
    }

    private static void writeJson(HttpServletResponse response, String message) throws IOException {
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(JSON.writeValueAsString(Map.of("error", message)));
    }
}
