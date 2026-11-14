package com.aegis.surveillance;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/surveillance")
@RequiredArgsConstructor
public class SurveillanceController {

    private final TraderRiskRepository riskRepo;
    private final WashTradeRingRepository washRepo;

    @GetMapping("/alerts")
    public Map<String, Object> getAllAlerts() {
        return Map.of(
                "spoofingSuspects", getSpoofingSuspects(2.0),
                "washTradeRings", getWashTradeRings(3),
                "velocityAnomalies", getVelocityAnomalies(10),
                "allTraderMetrics", riskRepo.findAll()
        );
    }

    @GetMapping("/spoofing")
    public List<TraderRiskMetrics> getSpoofingSuspects(@RequestParam(defaultValue = "2.0") double minRatio) {
        return riskRepo.findByCancelToFillRatioGreaterThanEqualAndTotalCancelledGreaterThanEqual(minRatio, 3);
    }

    @GetMapping("/wash-rings")
    public List<WashTradeRingRecord> getWashTradeRings(@RequestParam(defaultValue = "3") int minCrossTrades) {
        return washRepo.findAll().stream()
                .filter(r -> r.getCrossTradesCount() >= minCrossTrades)
                .toList();
    }

    @GetMapping("/velocity")
    public List<TraderRiskMetrics> getVelocityAnomalies(@RequestParam(defaultValue = "10") int minVelocity) {
        return riskRepo.findByPeakVelocityPerSecondGreaterThanEqual(minVelocity);
    }
}
