package com.aegis.surveillance;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "trader_risk_metrics")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TraderRiskMetrics {
    @Id
    private String userId;
    private String lastTicker;
    private int totalSubmitted;
    private int totalCancelled;
    private int totalFilled;
    private int totalRejected;
    private double cancelToFillRatio;
    private long currentSecondEpoch;
    private int currentSecondCount;
    private int peakVelocityPerSecond;
    private Instant updatedAt;

    public boolean isHighRiskSpoofer(double thresholdRatio, int minCancels) {
        return cancelToFillRatio >= thresholdRatio && totalCancelled >= minCancels;
    }

    public boolean isFlooding(int thresholdVelocity) {
        return peakVelocityPerSecond >= thresholdVelocity;
    }

    public int netTrades() {
        return totalSubmitted - totalCancelled - totalRejected;
    }
}
