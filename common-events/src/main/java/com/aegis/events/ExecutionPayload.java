package com.aegis.events;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Domain payload published to execution-events representing trade matches and order cancellations.
 */
public record ExecutionPayload(
        String executionType, // "TradeExecuted" or "OrderCancelled"
        String tradeId,       // Deterministic: partition-offset-seq (for idempotent deduplication in Wallet)
        String ticker,
        String buyOrderId,
        String sellOrderId,
        String buyerUserId,
        String sellerUserId,
        String cancelledOrderId,
        String cancelledUserId,
        BigDecimal price,
        int quantity,
        Instant executedAt
) {
    public boolean isTrade() {
        return "TradeExecuted".equalsIgnoreCase(executionType);
    }

    public boolean isCancel() {
        return "OrderCancelled".equalsIgnoreCase(executionType);
    }

    public BigDecimal tradeValue() {
        return (price != null && quantity > 0)
                ? price.multiply(BigDecimal.valueOf(quantity))
                : BigDecimal.ZERO;
    }
}
