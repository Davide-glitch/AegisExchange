package com.aegis.wallet.repo;

import com.aegis.wallet.entity.TraderAccount;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.Optional;

public interface TraderAccountRepository extends JpaRepository<TraderAccount, String> {

    /** SELECT ... FOR UPDATE: use for every read-modify-write of a balance. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<TraderAccount> findLockedByUserId(String userId);
}
