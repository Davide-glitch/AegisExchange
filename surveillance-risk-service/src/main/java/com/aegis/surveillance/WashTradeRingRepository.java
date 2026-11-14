package com.aegis.surveillance;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface WashTradeRingRepository extends JpaRepository<WashTradeRingRecord, Long> {
    Optional<WashTradeRingRecord> findByTraderAAndTraderBAndTicker(String traderA, String traderB, String ticker);
}
