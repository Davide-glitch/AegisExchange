package com.aegis.wallet.auth;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface SigningKeyRepository extends JpaRepository<SigningKeyEntity, String> {
    Optional<SigningKeyEntity> findFirstByOrderByCreatedAtDesc();
}
