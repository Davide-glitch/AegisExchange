package com.aegis.wallet.repo;

import com.aegis.wallet.entity.WalletOrderRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface WalletOrderRepository extends JpaRepository<WalletOrderRecord, String> {

    /** A trader's most recent orders, newest first (the trading desk's "My orders"). */
    List<WalletOrderRecord> findTop50ByUserIdOrderByCreatedAtDesc(String userId);
}
