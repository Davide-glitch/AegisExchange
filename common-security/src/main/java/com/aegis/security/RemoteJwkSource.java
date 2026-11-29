package com.aegis.security;

import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.text.ParseException;
import java.util.List;

/**
 * The token issuer's public keys, fetched from Node-2's JWKS endpoint and then kept in memory.
 *
 * <p>Node-2 only creates a new signing key when it starts with an empty database (a new cluster),
 * so the keys are cached for good: if Node-2 crashes, every other node keeps validating tokens on
 * its own. A token signed with an unknown key id (a new cluster) triggers a refetch, at most once
 * every {@value #MIN_REFRESH_INTERVAL_MS} ms, so forged key ids cannot flood Node-2.
 */
public class RemoteJwkSource implements JWKSource<SecurityContext> {

    static final long MIN_REFRESH_INTERVAL_MS = 3_000;
    private static final int CONNECT_TIMEOUT_MS = 2_000;
    private static final int READ_TIMEOUT_MS = 3_000;
    private static final int SIZE_LIMIT_BYTES = 64 * 1024;

    private final URL jwksUrl;
    private volatile JWKSet cached = new JWKSet();
    private long lastFetchMs = Long.MIN_VALUE / 2;

    public RemoteJwkSource(String jwksUrl) {
        try {
            this.jwksUrl = URI.create(jwksUrl).toURL();
        } catch (MalformedURLException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid JWKS URL: " + jwksUrl, e);
        }
    }

    @Override
    public List<JWK> get(JWKSelector selector, SecurityContext context) throws KeySourceException {
        List<JWK> matches = selector.select(cached);
        if (!matches.isEmpty()) {
            return matches;
        }
        return selector.select(refresh());
    }

    private synchronized JWKSet refresh() throws KeySourceException {
        long now = System.currentTimeMillis();
        if (now - lastFetchMs < MIN_REFRESH_INTERVAL_MS) {
            return cached;
        }
        lastFetchMs = now;
        try {
            cached = JWKSet.load(jwksUrl, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, SIZE_LIMIT_BYTES);
            return cached;
        } catch (IOException | ParseException e) {
            throw new KeySourceException("Token issuer Node-2 unreachable at " + jwksUrl + ": " + e.getMessage(), e);
        }
    }
}
