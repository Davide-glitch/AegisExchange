package com.aegis.marketdata;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface RestingOrderRepository extends JpaRepository<RestingOrderEntity, String> {
    Optional<RestingOrderEntity> findTopByTickerAndSideAndRemainingQtyGreaterThanAndCancelledFalseOrderByPriceDesc(String ticker, String side, int qty);
    Optional<RestingOrderEntity> findTopByTickerAndSideAndRemainingQtyGreaterThanAndCancelledFalseOrderByPriceAsc(String ticker, String side, int qty);
    long countByTickerAndRemainingQtyGreaterThanAndCancelledFalse(String ticker, int qty);
}
