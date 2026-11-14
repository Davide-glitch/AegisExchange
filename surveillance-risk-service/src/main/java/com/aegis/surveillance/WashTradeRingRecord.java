package com.aegis.surveillance;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "wash_trade_rings")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class WashTradeRingRecord {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String traderA;
    private String traderB;
    private String ticker;
    private int crossTradesCount;
    private Instant detectedAt;
}
