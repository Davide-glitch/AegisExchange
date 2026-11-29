package com.aegis.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Token verification on the nodes other than Node-2: public keys come from Node-2's JWKS endpoint
 * once, then verification keeps working without it.
 */
class RemoteJwkSourceTest {

    private RSAKey node2Key;
    private HttpServer node2;
    private final AtomicInteger jwksDownloads = new AtomicInteger();
    private String jwksUrl;

    @BeforeEach
    void startFakeNode2() throws Exception {
        node2Key = new RSAKeyGenerator(2048).keyID("node2-key").generate();
        node2 = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        node2.createContext("/api/auth/jwks", exchange -> {
            jwksDownloads.incrementAndGet();
            byte[] body = new JWKSet(node2Key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        node2.start();
        jwksUrl = "http://127.0.0.1:" + node2.getAddress().getPort() + "/api/auth/jwks";
    }

    @AfterEach
    void stopFakeNode2() {
        node2.stop(0);
    }

    private static String sign(RSAKey key, String subject, String issuer, long expiresInMs) throws JOSEException {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                new JWTClaimsSet.Builder()
                        .subject(subject)
                        .issuer(issuer)
                        .issueTime(new Date())
                        .expirationTime(new Date(System.currentTimeMillis() + expiresInMs))
                        .claim(AegisRoles.ROLES_CLAIM, List.of(AegisRoles.TRADER))
                        .build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    @Test
    void keepsVerifyingWithCachedKeysWhileNode2IsDown() throws Exception {
        JwtDecoder decoder = AegisSecurity.remoteJwtDecoder(jwksUrl);
        assertEquals("trader-1", decoder.decode(sign(node2Key, "trader-1", AegisRoles.ISSUER, 60_000)).getSubject());

        node2.stop(0); // Node-2 crashes
        assertEquals("trader-2", decoder.decode(sign(node2Key, "trader-2", AegisRoles.ISSUER, 60_000)).getSubject());
        assertEquals(1, jwksDownloads.get(), "the keys are downloaded once, not per request");
    }

    @Test
    void rejectsForgedExpiredAndForeignTokens() throws Exception {
        JwtDecoder decoder = AegisSecurity.remoteJwtDecoder(jwksUrl);
        RSAKey attackerKey = new RSAKeyGenerator(2048).keyID("node2-key").generate(); // same kid, other key

        assertThrows(JwtException.class, () -> decoder.decode(sign(attackerKey, "officer", AegisRoles.ISSUER, 60_000)));
        assertThrows(JwtException.class, () -> decoder.decode(sign(node2Key, "trader-1", "someone-else", 60_000)));
        // Expired more than the 60 s clock skew ago
        assertThrows(JwtException.class, () -> decoder.decode(sign(node2Key, "trader-1", AegisRoles.ISSUER, -120_000)));
    }

    @Test
    void anUnknownKeyIdIsRefetchedButRateLimited() throws Exception {
        JwtDecoder decoder = AegisSecurity.remoteJwtDecoder(jwksUrl);
        RSAKey otherKey = new RSAKeyGenerator(2048).keyID("unknown-key").generate();
        for (int i = 0; i < 5; i++) {
            assertThrows(JwtException.class, () -> decoder.decode(sign(otherKey, "x", AegisRoles.ISSUER, 60_000)));
        }
        assertEquals(1, jwksDownloads.get(), "a flood of unknown key ids must not flood Node-2");
    }

    @Test
    void theIssuerBeingDownOnFirstUseIsAnAuthenticationFailure() throws IOException, JOSEException {
        node2.stop(0);
        JwtDecoder decoder = AegisSecurity.remoteJwtDecoder(jwksUrl);
        String token = sign(node2Key, "trader-1", AegisRoles.ISSUER, 60_000);
        assertThrows(JwtException.class, () -> decoder.decode(token));
    }
}
