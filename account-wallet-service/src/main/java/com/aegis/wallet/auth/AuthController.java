package com.aegis.wallet.auth;

import com.aegis.security.AegisRoles;
import com.aegis.security.AegisSecurity;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Node-2 is the identity provider of the exchange (it owns the accounts). Clients sign in here,
 * through the gateway at {@code /api/auth}, and send the returned token as
 * {@code Authorization: Bearer <token>} to every other node.
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    public record Credentials(String username, String password) {}

    private final AuthService authService;
    private final TokenService tokenService;

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody(required = false) Credentials credentials) {
        if (credentials == null || credentials.username() == null || credentials.password() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "username and password are required"));
        }
        return switch (authService.authenticate(credentials.username(), credentials.password())) {
            case AuthService.LoginResult.Success s -> ResponseEntity.ok(tokenResponse(s.user()));
            case AuthService.LoginResult.BadCredentials b -> ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Invalid username or password"));
            case AuthService.LoginResult.Locked l -> ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(l.retryAfterSeconds()))
                    .body(Map.of("error", "Too many failed sign-ins: try again in " + l.retryAfterSeconds() + " s"));
        };
    }

    /** Self-service sign-up of a trader; answers like a successful login (the new trader is signed in). */
    @PostMapping("/register")
    public ResponseEntity<Map<String, Object>> register(@RequestBody(required = false) Credentials credentials) {
        if (credentials == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "username and password are required"));
        }
        try {
            UserCredential user = authService.registerTrader(credentials.username(), credentials.password());
            return ResponseEntity.status(HttpStatus.CREATED).body(tokenResponse(user));
        } catch (AuthService.RegistrationException e) {
            return ResponseEntity.status(e.isConflict() ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST)
                    .body(Map.of("error", e.getMessage()));
        }
    }

    /** Public signing keys (RFC 7517) for the other nodes to verify tokens with. */
    @GetMapping("/jwks")
    public ResponseEntity<Map<String, Object>> jwks() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic())
                .body(tokenService.publicJwks());
    }

    /** Who the presented token belongs to (handy with curl). */
    @GetMapping("/whoami")
    public Map<String, Object> whoAmI(Authentication auth) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userId", auth.getName());
        body.put("roles", AegisSecurity.rolesOf(auth));
        if (auth instanceof JwtAuthenticationToken jwt) {
            body.put("displayName", jwt.getToken().getClaimAsString(AegisRoles.NAME_CLAIM));
            body.put("issuer", jwt.getToken().getClaimAsString("iss"));
            body.put("expiresAt", jwt.getToken().getExpiresAt());
        }
        return body;
    }

    private Map<String, Object> tokenResponse(UserCredential user) {
        TokenService.IssuedToken token = tokenService.issue(user);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("accessToken", token.accessToken());
        body.put("tokenType", "Bearer");
        body.put("expiresIn", token.expiresIn());
        body.put("expiresAt", token.expiresAt());
        body.put("userId", user.getUsername());
        body.put("role", user.getRole());
        body.put("displayName", user.getDisplayName());
        return body;
    }
}
