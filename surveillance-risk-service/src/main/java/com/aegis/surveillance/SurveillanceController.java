package com.aegis.surveillance;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Tag(name = "Surveillance", description = "Market-abuse detectors (roles OFFICER and AGENT; traders get 403)")
@RestController
@RequestMapping("/api/surveillance")
@RequiredArgsConstructor
public class SurveillanceController {

    private final TraderRiskRepository riskRepo;
    private final WashTradeRingRepository washRepo;

    @Operation(summary = "All alerts in one view",
            description = "Roles: OFFICER, AGENT. Spoofing suspects, wash-trade rings and order-flood anomalies at the "
                    + "policy thresholds (cancel/fill >= 2 with >= 3 cancels; >= 3 trades between a pair; >= 10 orders "
                    + "in one second), plus every trader's metrics.")
    @GetMapping("/alerts")
    public Map<String, Object> getAllAlerts() {
        return Map.of(
                "spoofingSuspects", getSpoofingSuspects(2.0),
                "washTradeRings", getWashTradeRings(3),
                "velocityAnomalies", getVelocityAnomalies(10),
                "allTraderMetrics", riskRepo.findAll()
        );
    }

    @Operation(summary = "Spoofing suspects",
            description = "Roles: OFFICER, AGENT. Traders whose cancelled/filled ratio is at least minRatio and who "
                    + "cancelled at least 3 orders: orders placed to fake demand, never meant to trade.")
    @GetMapping("/spoofing")
    public List<TraderRiskMetrics> getSpoofingSuspects(@RequestParam(defaultValue = "2.0") double minRatio) {
        return riskRepo.findByCancelToFillRatioGreaterThanEqualAndTotalCancelledGreaterThanEqual(minRatio, 3);
    }

    @Operation(summary = "Wash-trade rings",
            description = "Roles: OFFICER, AGENT. Pairs of traders that traded with each other at least "
                    + "minCrossTrades times on the same stock: volume without a real change of owner.")
    @GetMapping("/wash-rings")
    public List<WashTradeRingRecord> getWashTradeRings(@RequestParam(defaultValue = "3") int minCrossTrades) {
        return washRepo.findAll().stream()
                .filter(r -> r.getCrossTradesCount() >= minCrossTrades)
                .toList();
    }

    @Operation(summary = "Order-flood anomalies",
            description = "Roles: OFFICER, AGENT. Traders whose peak rate reached minVelocity orders in one second.")
    @GetMapping("/velocity")
    public List<TraderRiskMetrics> getVelocityAnomalies(@RequestParam(defaultValue = "10") int minVelocity) {
        return riskRepo.findByPeakVelocityPerSecondGreaterThanEqual(minVelocity);
    }
}
