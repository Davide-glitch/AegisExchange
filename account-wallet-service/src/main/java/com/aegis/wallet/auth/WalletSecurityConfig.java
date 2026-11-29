package com.aegis.wallet.auth;

import com.aegis.security.AegisRoles;
import com.aegis.security.AegisSecurity;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

import static com.aegis.security.AegisRoles.OFFICER;
import static com.aegis.security.AegisRoles.TRADER;

/** Node-2 access rules. Ownership (a trader only sees its own wallet) is checked in the controller. */
@Configuration
public class WalletSecurityConfig {

    @Bean
    SecurityFilterChain walletSecurity(HttpSecurity http) throws Exception {
        AegisSecurity.resourceServer(http).authorizeHttpRequests(a -> a
                .requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/register").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/auth/jwks").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/auth/whoami").authenticated()
                .requestMatchers(AegisSecurity.PUBLIC_PATHS).permitAll()
                .requestMatchers(HttpMethod.GET, "/api/accounts/me", "/api/accounts/me/orders").hasAnyRole(TRADER, OFFICER)
                .requestMatchers(HttpMethod.POST, "/api/accounts/*/deposit").hasAnyRole(TRADER, OFFICER)
                .requestMatchers(HttpMethod.POST, "/api/accounts").hasRole(OFFICER)
                .anyRequest().denyAll());
        return http.build();
    }

    /** Node-2 holds the key pair, so it verifies tokens with its own public key (no JWKS download). */
    @Bean
    JwtDecoder jwtDecoder(TokenService tokens) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(tokens.publicKey())
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(AegisRoles.ISSUER));
        return decoder;
    }
}
