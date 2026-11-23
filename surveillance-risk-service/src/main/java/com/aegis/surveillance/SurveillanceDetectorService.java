package com.aegis.surveillance;

import com.aegis.events.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Slf4j
@Service
@RequiredArgsConstructor
public class SurveillanceDetectorService {

    private final TraderRiskRepository riskRepo;
    private final WashTradeRingRepository washRepo;
    private final ObjectMapper objectMapper;

    @KafkaListener(topics = {Topics.ORDER_REQUESTS, Topics.ORDER_ACCEPTED})
    @Transactional
    public void onOrderStream(MessageEnvelope<?> rawEnvelope) {
        if (!Topics.ORDER_REQUESTS.equals(rawEnvelope.getHeader().getTopicChannel())) {
            return;
        }
        OrderPayload order = objectMapper.convertValue(rawEnvelope.getBody(), OrderPayload.class);
        TraderRiskMetrics m = getOrCreate(order.userId(), order.ticker());

        if ("NEW".equalsIgnoreCase(order.orderType())) {
            m.setTotalSubmitted(m.getTotalSubmitted() + 1);
        }

        // Bucket by when ingestion created the event, not when we consume it: this service replays
        // the topic from the earliest offset on every start, and wall-clock time would cram that
        // whole history into a few seconds and flag everyone as flooding.
        Instant eventTime = rawEnvelope.getHeader().getTimestamp();
        long eventSec = (eventTime != null ? eventTime : Instant.now()).getEpochSecond();
        if (m.getCurrentSecondEpoch() == eventSec) {
            m.setCurrentSecondCount(m.getCurrentSecondCount() + 1);
        } else if (eventSec > m.getCurrentSecondEpoch()) {
            m.setCurrentSecondEpoch(eventSec);
            m.setCurrentSecondCount(1);
        } // else: late event from an already-closed second (e.g. clock skew between ingestion nodes); ignore
        if (m.getCurrentSecondCount() > m.getPeakVelocityPerSecond()) {
            m.setPeakVelocityPerSecond(m.getCurrentSecondCount());
        }
        recalculateRatio(m);
        riskRepo.save(m);
    }

    @KafkaListener(topics = Topics.ORDER_REJECTED)
    @Transactional
    public void onOrderRejected(MessageEnvelope<?> rawEnvelope) {
        OrderPayload order = objectMapper.convertValue(rawEnvelope.getBody(), OrderPayload.class);
        TraderRiskMetrics m = getOrCreate(order.userId(), order.ticker());
        m.setTotalRejected(m.getTotalRejected() + 1);
        m.setUpdatedAt(Instant.now());
        riskRepo.save(m);
    }

    @KafkaListener(topics = Topics.EXECUTION_EVENTS)
    @Transactional
    public void onExecutionEvent(MessageEnvelope<?> rawEnvelope) {
        ExecutionPayload exec = objectMapper.convertValue(rawEnvelope.getBody(), ExecutionPayload.class);

        if ("OrderCancelled".equals(exec.executionType())) {
            TraderRiskMetrics m = getOrCreate(exec.cancelledUserId(), exec.ticker());
            m.setTotalCancelled(m.getTotalCancelled() + 1);
            recalculateRatio(m);
            riskRepo.save(m);
        } else if ("TradeExecuted".equals(exec.executionType())) {
            TraderRiskMetrics buyer = getOrCreate(exec.buyerUserId(), exec.ticker());
            buyer.setTotalFilled(buyer.getTotalFilled() + 1);
            recalculateRatio(buyer);
            riskRepo.save(buyer);

            TraderRiskMetrics seller = getOrCreate(exec.sellerUserId(), exec.ticker());
            seller.setTotalFilled(seller.getTotalFilled() + 1);
            recalculateRatio(seller);
            riskRepo.save(seller);

            // Detect Wash-Trading rings (repeated self-dealing or A<->B pair trading)
            String first = exec.buyerUserId().compareTo(exec.sellerUserId()) <= 0 ? exec.buyerUserId() : exec.sellerUserId();
            String second = exec.buyerUserId().compareTo(exec.sellerUserId()) <= 0 ? exec.sellerUserId() : exec.buyerUserId();

            WashTradeRingRecord ring = washRepo.findByTraderAAndTraderBAndTicker(first, second, exec.ticker())
                    .orElse(new WashTradeRingRecord(null, first, second, exec.ticker(), 0, Instant.now()));
            ring.setCrossTradesCount(ring.getCrossTradesCount() + 1);
            ring.setDetectedAt(Instant.now());
            washRepo.save(ring);
            if (ring.getCrossTradesCount() >= 3) {
                log.warn("Detected wash trade threshold reached between {} and {} on {} (count: {})",
                        first, second, exec.ticker(), ring.getCrossTradesCount());
            }
        }
    }

    @KafkaListener(topics = Topics.ENFORCEMENT_EVENTS)
    public void onEnforcementEvent(MessageEnvelope<?> rawEnvelope) {
        EnforcementPayload enf = objectMapper.convertValue(rawEnvelope.getBody(), EnforcementPayload.class);
        log.info("Surveillance recorded enforcement event: {} on {}", enf.actionType(), enf.targetId());
    }

    private TraderRiskMetrics getOrCreate(String userId, String ticker) {
        return riskRepo.findById(userId).orElse(new TraderRiskMetrics(
                userId, ticker, 0, 0, 0, 0, 0.0, 0L, 0, 0, Instant.now()
        ));
    }

    private void recalculateRatio(TraderRiskMetrics m) {
        m.setCancelToFillRatio((double) m.getTotalCancelled() / Math.max(1, m.getTotalFilled()));
        m.setUpdatedAt(Instant.now());
        if (m.isHighRiskSpoofer(2.0, 3)) {
            log.warn("High spoofing ratio detected for user {}: ratio={}, cancels={}",
                    m.getUserId(), String.format("%.2f", m.getCancelToFillRatio()), m.getTotalCancelled());
        }
    }
}
