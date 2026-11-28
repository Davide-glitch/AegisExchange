package com.aegis.matching.enforcement;

import com.aegis.events.EnforcementPayload;
import com.aegis.events.MessageEnvelope;
import com.aegis.events.Topics;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.ConsumerSeekAware;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory set of halted tickers for this matching node.
 *
 * The set lives only in memory, so the enforcement topic is replayed from the beginning
 * every time partitions are assigned. Otherwise a restart would resume from the committed
 * offset and silently forget every halt issued before it.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TickerHaltRegistry implements ConsumerSeekAware {

    private final ObjectMapper objectMapper;
    private final Set<String> haltedTickers = ConcurrentHashMap.newKeySet();

    @Value("${node.id:node-3a}")
    private String nodeId;

    @Override
    public void onPartitionsAssigned(Map<TopicPartition, Long> assignments, ConsumerSeekCallback callback) {
        callback.seekToBeginning(assignments.keySet());
    }

    @KafkaListener(topics = Topics.ENFORCEMENT_EVENTS, groupId = "matching-enforcement-${node.id}")
    public void onEnforcementEvent(MessageEnvelope<?> rawEnvelope) {
        EnforcementPayload payload = objectMapper.convertValue(rawEnvelope.getBody(), EnforcementPayload.class);
        if (payload.targetId() == null) return;
        String ticker = payload.targetId().toUpperCase();
        if ("HALT_TICKER".equals(payload.actionType())) {
            haltedTickers.add(ticker);
            log.warn("[{}] HALT_TICKER activated for {}", nodeId, ticker);
        } else if ("RESUME_TICKER".equals(payload.actionType())) {
            haltedTickers.remove(ticker);
            log.warn("[{}] RESUME_TICKER: {} trades again", nodeId, ticker);
        }
    }

    public boolean isHalted(String ticker) {
        return ticker != null && haltedTickers.contains(ticker.toUpperCase());
    }
}
