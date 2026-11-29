package com.aegis.security;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Signs a non-human client (a simulator bot, the AI agent, the MCP server) in at Node-2 with its
 * own credentials and caches the access token until shortly before it expires. Machine
 * identities therefore use short-lived tokens without anyone handling them.
 *
 * <p>After a 401, call {@link #invalidate()}: the next {@link #token()} signs in again (e.g. a new
 * cluster whose Node-2 has a new signing key).
 */
public class ServiceTokenClient {

    private final RestClient restClient;
    private final String loginUrl;
    private final String username;
    private final String password;

    private String token;
    private Instant renewAt = Instant.EPOCH;

    /**
     * @param authBaseUrl Node-2 directly ({@code http://host:8083}) or the gateway ({@code http://host:8080})
     */
    public ServiceTokenClient(String authBaseUrl, String username, String password) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(Duration.ofSeconds(10));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
        this.loginUrl = AegisSecurityAutoConfiguration.stripSlash(authBaseUrl) + "/api/auth/login";
        this.username = username;
        this.password = password;
    }

    public String username() {
        return username;
    }

    /** A valid access token, signing in again when the cached one is about to expire. */
    public synchronized String token() {
        if (token == null || Instant.now().isAfter(renewAt)) {
            signIn();
        }
        return token;
    }

    /** {@code "Bearer <token>"}, ready for the Authorization header. */
    public String authorizationHeader() {
        return "Bearer " + token();
    }

    /** Forgets the cached token so the next call signs in again. */
    public synchronized void invalidate() {
        token = null;
    }

    private void signIn() {
        JsonNode response;
        try {
            response = restClient.post()
                    .uri(loginUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("username", username, "password", password))
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw new IllegalStateException("Node-2 refused the sign-in of " + username + " ("
                    + e.getStatusCode().value() + "): " + e.getResponseBodyAsString());
        } catch (Exception e) {
            throw new IllegalStateException("Token issuer Node-2 unreachable at " + loginUrl + ": " + e.getMessage());
        }
        String accessToken = response == null ? "" : response.path("accessToken").asText("");
        if (accessToken.isEmpty()) {
            throw new IllegalStateException("Node-2 returned no access token for " + username);
        }
        long expiresIn = response.path("expiresIn").asLong(900);
        token = accessToken;
        // Renew a minute early (or halfway for very short tokens), so a token never expires mid-call
        renewAt = Instant.now().plusSeconds(Math.max(expiresIn / 2, expiresIn - 60));
    }
}
