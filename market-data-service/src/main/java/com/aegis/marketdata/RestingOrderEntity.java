package com.aegis.marketdata;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * An order resting in the book, rebuilt from events. order-accepted and execution-events are
 * separate topics, so a fill or cancel can arrive before the order itself: side/price stay null
 * and remainingQty goes negative until the order-accepted event fills them in.
 */
@Entity
@Table(name = "resting_orders")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class RestingOrderEntity {
    @Id
    private String orderId;
    private String ticker;
    private String side;
    private BigDecimal price;
    private int remainingQty;
    private boolean cancelled;
}
