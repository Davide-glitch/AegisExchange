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

/** A login identity. Passwords are stored only as BCrypt hashes. */
@Entity
@Table(name = "user_credentials")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UserCredential {
    @Id
    private String username;
    @ToString.Exclude
    @Column(nullable = false, length = 100)
    private String passwordHash;
    @Column(nullable = false, length = 16)
    private String role;          // TRADER, OFFICER or AGENT (com.aegis.security.AegisRoles)
    private String displayName;
    private Instant createdAt;
}
