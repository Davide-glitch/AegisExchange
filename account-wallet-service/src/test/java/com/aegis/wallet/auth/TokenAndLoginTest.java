package com.aegis.wallet.auth;

import com.aegis.security.AegisRoles;
import com.aegis.security.AegisSecurity;
import com.aegis.wallet.repo.ShareHoldingRepository;
import com.aegis.wallet.repo.TraderAccountRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Node-2 as identity provider: RS256 tokens other nodes can verify, BCrypt passwords, lockout. */
class TokenAndLoginTest {

    private static TokenService newIssuer(SigningKeyRepository keys) {
        return new TokenService(keys, Duration.ofHours(8), Duration.ofMinutes(15));
    }

    private static SigningKeyRepository emptyKeyStore() {
        SigningKeyRepository keys = mock(SigningKeyRepository.class);
        when(keys.findFirstByOrderByCreatedAtDesc()).thenReturn(Optional.empty());
        return keys;
    }

    private static NimbusJwtDecoder verifierFor(TokenService issuer) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(issuer.publicKey())
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(AegisRoles.ISSUER));
        return decoder;
    }

    private static UserCredential user(String name, String role) {
        return new UserCredential(name, "hash", role, name, Instant.now());
    }

    @Test
    void issuedTokensCarryTheSubjectRoleAndIssuerAndMapToSpringRoles() {
        TokenService issuer = newIssuer(emptyKeyStore());
        TokenService.IssuedToken token = issuer.issue(user("officer", AegisRoles.OFFICER));

        Jwt jwt = verifierFor(issuer).decode(token.accessToken());
        assertEquals("officer", jwt.getSubject());
        assertEquals(AegisRoles.ISSUER, jwt.getClaimAsString("iss"));
        assertEquals(issuer.keyId(), jwt.getHeaders().get("kid"));
        assertEquals(8 * 3600, token.expiresIn());

        var authorities = AegisSecurity.jwtAuthenticationConverter().convert(jwt).getAuthorities()
                .stream().map(GrantedAuthority::getAuthority).toList();
        assertEquals(java.util.List.of("ROLE_OFFICER"), authorities);
    }

    @Test
    void machineIdentitiesGetShortLivedTokens() {
        TokenService issuer = newIssuer(emptyKeyStore());
        assertEquals(15 * 60, issuer.issue(user("secops-agent", AegisRoles.AGENT)).expiresIn());
    }

    @Test
    void aTokenFromAnotherKeyOrATamperedTokenIsRejected() {
        TokenService issuer = newIssuer(emptyKeyStore());
        TokenService forger = newIssuer(emptyKeyStore());
        String forged = forger.issue(user("officer", AegisRoles.OFFICER)).accessToken();
        assertThrows(JwtException.class, () -> verifierFor(issuer).decode(forged));

        String genuine = issuer.issue(user("trader-1", AegisRoles.TRADER)).accessToken();
        String[] parts = genuine.split("\\.");
        // Swap in a payload claiming another subject: the signature no longer matches
        String otherPayload = forger.issue(user("officer", AegisRoles.OFFICER)).accessToken().split("\\.")[1];
        String tampered = parts[0] + "." + otherPayload + "." + parts[2];
        assertThrows(JwtException.class, () -> verifierFor(issuer).decode(tampered));
    }

    @Test
    void theSigningKeySurvivesARestart() {
        SigningKeyRepository keys = emptyKeyStore();
        TokenService first = newIssuer(keys);
        var saved = org.mockito.ArgumentCaptor.forClass(SigningKeyEntity.class);
        verify(keys).save(saved.capture());

        SigningKeyRepository restarted = mock(SigningKeyRepository.class);
        when(restarted.findFirstByOrderByCreatedAtDesc()).thenReturn(Optional.of(saved.getValue()));
        TokenService second = newIssuer(restarted);

        assertEquals(first.keyId(), second.keyId());
        String token = first.issue(user("trader-1", AegisRoles.TRADER)).accessToken();
        assertEquals("trader-1", verifierFor(second).decode(token).getSubject());
    }

    @Test
    void fiveWrongPasswordsLockTheUsername() {
        UserCredentialRepository users = mock(UserCredentialRepository.class);
        AuthService auth = new AuthService(users, mock(TraderAccountRepository.class), mock(ShareHoldingRepository.class),
                "trader-pass", "officer-pass", "agent", "mcp");
        String hash = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("officer-pass");
        when(users.findById("officer")).thenReturn(Optional.of(
                new UserCredential("officer", hash, AegisRoles.OFFICER, "Compliance Officer", Instant.now())));

        assertInstanceOf(AuthService.LoginResult.Success.class, auth.authenticate("officer", "officer-pass"));
        for (int i = 0; i < 5; i++) {
            assertInstanceOf(AuthService.LoginResult.BadCredentials.class, auth.authenticate("officer", "guess-" + i));
        }
        // Even the right password is refused while locked
        assertInstanceOf(AuthService.LoginResult.Locked.class, auth.authenticate("officer", "officer-pass"));
    }

    @Test
    void unknownUsersAndOversizedPasswordsAreBadCredentials() {
        UserCredentialRepository users = mock(UserCredentialRepository.class);
        when(users.findById(any())).thenReturn(Optional.empty());
        AuthService auth = new AuthService(users, mock(TraderAccountRepository.class), mock(ShareHoldingRepository.class),
                "trader-pass", "officer-pass", "agent", "mcp");
        assertInstanceOf(AuthService.LoginResult.BadCredentials.class, auth.authenticate("nobody", "whatever"));
        assertInstanceOf(AuthService.LoginResult.BadCredentials.class, auth.authenticate("nobody", "x".repeat(100)));
    }

    @Test
    void registrationRefusesReservedNamesAndWeakPasswords() {
        UserCredentialRepository users = mock(UserCredentialRepository.class);
        AuthService auth = new AuthService(users, mock(TraderAccountRepository.class), mock(ShareHoldingRepository.class),
                "trader-pass", "officer-pass", "agent", "mcp");
        var reserved = assertThrows(AuthService.RegistrationException.class, () -> auth.registerTrader("officer", "long-enough-1"));
        assertTrue(reserved.isConflict());
        assertFalse(assertThrows(AuthService.RegistrationException.class,
                () -> auth.registerTrader("new-trader", "short")).isConflict());
        assertFalse(assertThrows(AuthService.RegistrationException.class,
                () -> auth.registerTrader("Bad Name!", "long-enough-1")).isConflict());
    }
}
