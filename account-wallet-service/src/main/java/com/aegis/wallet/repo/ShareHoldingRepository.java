package com.aegis.wallet.repo;

import com.aegis.wallet.entity.ShareHolding;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;

public interface ShareHoldingRepository extends JpaRepository<ShareHolding, Long> {
    Optional<ShareHolding> findByUserIdAndTicker(String userId, String ticker);
    List<ShareHolding> findByUserId(String userId);

    /** SELECT ... FOR UPDATE: use for every read-modify-write of a holding. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ShareHolding> findLockedByUserIdAndTicker(String userId, String ticker);
}
