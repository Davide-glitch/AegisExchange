package com.aegis.client;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.media.Schema;

import com.aegis.security.AegisRoles;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sign-in for the dashboard (backend-for-frontend pattern). Node-9 signs the user in at Node-2
 * and keeps the access token in an HttpOnly, SameSite=Strict cookie: the page's JavaScript never
 * sees the token (so an injected script cannot steal it), and other sites cannot make the browser
 * send it.
 */
@Tag(name = "Console session", description = "Sign-in with an HttpOnly cookie (the page never sees the token)")
@RestController
@RequestMapping("/dashboard")
@RequiredArgsConstructor
public class SessionController {

    public static final String COOKIE = "AEGIS_SESSION";

    public record Credentials(@Schema(example = "officer") String username,
                              @Schema(example = "officer-pass") String password) {}

    private final GatewayClient gateway;
    private final ObjectMapper objectMapper;

    @Operation(summary = "Sign in to the console",
            description = "Public. Signs in at Node-2 and stores the access token in the AEGIS_SESSION cookie "
                    + "(HttpOnly, SameSite=Strict); the answer has the role but never the token.")
    @SecurityRequirements
    @PostMapping("/login")
    public ResponseEntity<String> login(@RequestBody Credentials credentials) {
        return signIn("/api/auth/login", credentials);
    }

    /** Creates a trader account at Node-2 and signs it in. */
    @Operation(summary = "Open a trader account and sign in", description = "Public. Same rules as POST /api/auth/register on Node-2.")
    @SecurityRequirements
    @PostMapping("/register")
    public ResponseEntity<String> register(@RequestBody Credentials credentials) {
        return signIn("/api/auth/register", credentials);
    }

    @Operation(summary = "Sign out", description = "Public. Deletes the session cookie.")
    @SecurityRequirements
    @PostMapping("/logout")
    public ResponseEntity<Void> logout() {
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString()).build();
    }

    /** Who is signed in, from the verified token. */
    @Operation(summary = "Who is signed in", description = "Any signed-in role: userId, role, display name and token expiry.")
    @GetMapping("/session")
    public Map<String, Object> session(@AuthenticationPrincipal Jwt jwt) {
        List<String> roles = jwt.getClaimAsStringList(AegisRoles.ROLES_CLAIM);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userId", jwt.getSubject());
        body.put("role", roles == null || roles.isEmpty() ? "" : roles.get(0));
        body.put("displayName", jwt.getClaimAsString(AegisRoles.NAME_CLAIM));
        body.put("expiresAt", jwt.getExpiresAt());
        body.put("issuer", jwt.getClaimAsString("iss"));
        body.put("keyId", jwt.getHeaders().get("kid"));
        return body;
    }

    private ResponseEntity<String> signIn(String path, Credentials credentials) {
        GatewayClient.Response res = gateway.gateway(HttpMethod.POST, path, credentials, null);
        if (!res.ok()) {
            return ResponseEntity.status(res.status()).contentType(MediaType.APPLICATION_JSON).body(res.body());
        }
        try {
            JsonNode answer = objectMapper.readTree(res.body());
            String token = answer.path("accessToken").asText("");
            long expiresIn = answer.path("expiresIn").asLong(0);
            if (token.isEmpty() || expiresIn <= 0) {
                return ResponseEntity.status(502).contentType(MediaType.APPLICATION_JSON)
                        .body(gateway.errorJson("Node-2 returned no token"));
            }
            ObjectNode safe = ((ObjectNode) answer).deepCopy();
            safe.remove("accessToken");
            return ResponseEntity.status(res.status())
                    .header(HttpHeaders.SET_COOKIE, cookie(token, Duration.ofSeconds(expiresIn)).toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(objectMapper.writeValueAsString(safe));
        } catch (Exception e) {
            return ResponseEntity.status(502).contentType(MediaType.APPLICATION_JSON)
                    .body(gateway.errorJson("Unreadable sign-in answer: " + e.getMessage()));
        }
    }

    private static ResponseCookie cookie(String value, Duration maxAge) {
        // No "Secure" flag: the demo runs over plain HTTP on a LAN. Behind TLS it should be set.
        return ResponseCookie.from(COOKIE, value)
                .httpOnly(true)
                .sameSite("Strict")
                .path("/")
                .maxAge(maxAge)
                .build();
    }
}
