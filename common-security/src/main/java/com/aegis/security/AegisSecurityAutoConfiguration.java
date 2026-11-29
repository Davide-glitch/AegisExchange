package com.aegis.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.OAuth2ResourceServerAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/**
 * Gives every node that depends on common-security a {@link JwtDecoder} for Node-2's tokens.
 * Node-2 itself defines its own decoder (it holds the key pair), so this one backs off there.
 *
 * <p>{@code AUTH_URL} is Node-2's address, {@code http://localhost:8083} on one laptop and
 * {@code http://<Device B IP>:8083} on the other laptops.
 */
@AutoConfiguration(before = OAuth2ResourceServerAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AegisSecurityAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(JwtDecoder.class)
    public JwtDecoder aegisJwtDecoder(@Value("${aegis.security.auth-url:http://localhost:8083}") String authUrl) {
        return AegisSecurity.remoteJwtDecoder(stripSlash(authUrl) + "/api/auth/jwks");
    }

    static String stripSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
