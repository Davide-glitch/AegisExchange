package com.aegis.events;

import java.math.BigDecimal;

/**
 * Domain payload representing an order throughout its lifecycle (inbound request, accepted, or rejected).
 */
public record OrderPayload(
        String orderId,
        String userId,
        String ticker,
        String side,          // "BUY" or "SELL"
        String orderType,     // "NEW" or "CANCEL"
        BigDecimal price,
        int quantity,
        String rejectReason   // null unless published to order-rejected
) {
    public boolean isBuy() {
        return "BUY".equalsIgnoreCase(side);
    }

    public boolean isSell() {
        return "SELL".equalsIgnoreCase(side);
    }

    public boolean isCancel() {
        return "CANCEL".equalsIgnoreCase(orderType);
    }

    public boolean isNew() {
        return "NEW".equalsIgnoreCase(orderType);
    }

    public BigDecimal notionalValue() {
        return (price != null && quantity > 0)
                ? price.multiply(BigDecimal.valueOf(quantity))
                : BigDecimal.ZERO;
    }
}
