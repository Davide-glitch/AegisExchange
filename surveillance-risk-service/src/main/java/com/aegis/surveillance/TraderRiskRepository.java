package com.aegis.surveillance;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface TraderRiskRepository extends JpaRepository<TraderRiskMetrics, String> {
    List<TraderRiskMetrics> findByCancelToFillRatioGreaterThanEqualAndTotalCancelledGreaterThanEqual(double minRatio, int minCancels);
    List<TraderRiskMetrics> findByPeakVelocityPerSecondGreaterThanEqual(int minVelocity);
}
