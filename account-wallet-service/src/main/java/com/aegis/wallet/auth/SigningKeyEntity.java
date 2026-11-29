package com.aegis.wallet.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.time.Instant;

/**
 * Node-2's RSA token-signing key, kept in PostgreSQL so that a Node-2 restart keeps every issued
 * token valid. A new cluster (fresh database) gets a new key. A production system would keep the
 * private key in an HSM or a cloud KMS instead.
 */
@Entity
@Table(name = "auth_signing_keys")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SigningKeyEntity {
    @Id
    private String keyId;         // RFC 7638 thumbprint of the public key
    @Column(nullable = false, length = 1000)
    private String publicKey;     // Base64 X.509 SubjectPublicKeyInfo
    @ToString.Exclude
    @Column(nullable = false, length = 4000)
    private String privateKey;    // Base64 PKCS#8
    private Instant createdAt;
}
