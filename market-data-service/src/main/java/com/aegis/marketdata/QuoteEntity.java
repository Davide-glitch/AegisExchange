package com.aegis.marketdata;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "market_quotes")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class QuoteEntity {
    @Id
    private String ticker;
    private BigDecimal lastPrice;
    private BigDecimal bestBid;
    private BigDecimal bestAsk;
    private BigDecimal spread;
    private long cumulativeVolume;
    private int activeOrdersCount;
    private Instant updatedAt;
}
