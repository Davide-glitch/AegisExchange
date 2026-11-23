package com.aegis.ingestion;

import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Replays enforcement-events from the beginning on every assignment and reports when the
 * initial replay has caught up, so the node does not accept orders before it knows about
 * sanctions issued while it was down.
 *
 * Kept separate from EnforcementCacheService: the listener container factory depends on this
 * bean, and the cache's @KafkaListener depends on that factory.
 */
@Slf4j
@Component
public class EnforcementReplayTracker implements ConsumerAwareRebalanceListener {

    // Partition -> end offset that must be reached before the initial replay is complete
    private final Map<TopicPartition, Long> pendingEndOffsets = new ConcurrentHashMap<>();
    private volatile boolean ready = false;

    @Override
    public void onPartitionsAssigned(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        consumer.seekToBeginning(partitions);
        if (ready) {
            return; // later rebalances replay too (idempotent), but never block traffic again
        }
        Map<TopicPartition, Long> begin = consumer.beginningOffsets(partitions);
        Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
        for (TopicPartition tp : partitions) {
            if (end.getOrDefault(tp, 0L) > begin.getOrDefault(tp, 0L)) {
                pendingEndOffsets.put(tp, end.get(tp));
            }
        }
        log.info("Replaying enforcement state up to end offsets {}", pendingEndOffsets);
        markReadyIfCaughtUp();
    }

    public void recordProcessed(String topic, int partition, long offset) {
        pendingEndOffsets.computeIfPresent(new TopicPartition(topic, partition),
                (tp, endOffset) -> offset + 1 >= endOffset ? null : endOffset);
        markReadyIfCaughtUp();
    }

    public boolean isReady() {
        return ready;
    }

    private void markReadyIfCaughtUp() {
        if (!ready && pendingEndOffsets.isEmpty()) {
            ready = true;
            log.info("Enforcement state loaded; accepting orders");
        }
    }
}
