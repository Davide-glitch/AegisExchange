package com.aegis.wallet.auth;

import com.aegis.security.AegisRoles;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Issues the access tokens of the whole exchange: RS256-signed JWTs whose public key every other
 * node downloads from {@code GET /api/auth/jwks}. Only Node-2 holds the private key, so no other
 * node (even a compromised one) can forge a token.
 */
@Slf4j
@Service
public class TokenService {

    public record IssuedToken(String accessToken, long expiresIn, Instant expiresAt) {}

    private final RSAKey signingKey;
    private final JwtEncoder encoder;
    private final Duration humanTtl;
    private final Duration agentTtl;

    public TokenService(SigningKeyRepository keyRepo,
                        @Value("${aegis.auth.human-token-ttl:PT8H}") Duration humanTtl,
                        @Value("${aegis.auth.agent-token-ttl:PT15M}") Duration agentTtl) {
        this.signingKey = loadOrCreateKey(keyRepo);
        this.encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey)));
        this.humanTtl = humanTtl;
        this.agentTtl = agentTtl;
    }

    /** Signs a token for the user: sub = username, roles = [role], 8 h for people, 15 min for machines. */
    public IssuedToken issue(UserCredential user) {
        Duration ttl = AegisRoles.AGENT.equals(user.getRole()) ? agentTtl : humanTtl;
        Instant now = Instant.now();
        Instant expiresAt = now.plus(ttl);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(AegisRoles.ISSUER)
                .subject(user.getUsername())
                .issuedAt(now)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim(AegisRoles.ROLES_CLAIM, List.of(user.getRole()))
                .claim(AegisRoles.NAME_CLAIM, user.getDisplayName() == null ? user.getUsername() : user.getDisplayName())
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(signingKey.getKeyID()).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedToken(token, ttl.toSeconds(), expiresAt);
    }

    /** The public half of the signing key as a JWK Set (RFC 7517). */
    public Map<String, Object> publicJwks() {
        return new JWKSet(signingKey.toPublicJWK()).toJSONObject();
    }

    public RSAPublicKey publicKey() {
        try {
            return signingKey.toRSAPublicKey();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    public String keyId() {
        return signingKey.getKeyID();
    }

    private static RSAKey loadOrCreateKey(SigningKeyRepository keyRepo) {
        try {
            var stored = keyRepo.findFirstByOrderByCreatedAtDesc();
            if (stored.isPresent()) {
                KeyFactory rsa = KeyFactory.getInstance("RSA");
                RSAPublicKey pub = (RSAPublicKey) rsa.generatePublic(
                        new X509EncodedKeySpec(Base64.getDecoder().decode(stored.get().getPublicKey())));
                RSAPrivateKey priv = (RSAPrivateKey) rsa.generatePrivate(
                        new PKCS8EncodedKeySpec(Base64.getDecoder().decode(stored.get().getPrivateKey())));
                log.info("[Node-2 Auth] Loaded token signing key {}", stored.get().getKeyId());
                return build(pub, priv);
            }

            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            RSAKey key = build((RSAPublicKey) pair.getPublic(), (RSAPrivateKey) pair.getPrivate());
            keyRepo.save(new SigningKeyEntity(
                    key.getKeyID(),
                    Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                    Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
                    Instant.now()));
            log.info("[Node-2 Auth] Generated a new RSA-2048 token signing key {}", key.getKeyID());
            return key;
        } catch (GeneralSecurityException | JOSEException e) {
            throw new IllegalStateException("Cannot load or create the token signing key", e);
        }
    }

    private static RSAKey build(RSAPublicKey pub, RSAPrivateKey priv) throws JOSEException {
        return new RSAKey.Builder(pub)
                .privateKey(priv)
                .keyUse(KeyUse.SIGNATURE)
                .algorithm(JWSAlgorithm.RS256)
                .keyIDFromThumbprint()
                .build();
    }
}
