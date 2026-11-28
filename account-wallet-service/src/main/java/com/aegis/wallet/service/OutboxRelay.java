package com.aegis.wallet.service;

import com.aegis.events.MessageEnvelope;
import com.aegis.wallet.entity.OutboxEvent;
import com.aegis.wallet.repo.OutboxRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.TimeUnit;

/** Publishes committed outbox rows in order. At-least-once: consumers must tolerate duplicates. */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelay {

    private final OutboxRepository outbox;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @Scheduled(fixedDelay = 100)
    public void publishPending() {
        for (OutboxEvent event : outbox.findTop100ByPublishedAtIsNullOrderByIdAsc()) {
            try {
                MessageEnvelope<?> envelope = objectMapper.readValue(event.getPayload(), MessageEnvelope.class);
                kafkaTemplate.send(event.getTopic(), event.getKafkaPartition(), event.getMessageKey(), envelope)
                        .get(10, TimeUnit.SECONDS);
                event.setPublishedAt(Instant.now());
                outbox.save(event);
            } catch (Exception e) {
                log.warn("Outbox event {} not published yet, retrying: {}", event.getId(), e.getMessage());
                return; // stop here to keep the order; retry from this event next time
            }
        }
    }
}
