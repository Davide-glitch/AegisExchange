package com.aegis.matching.pipeline;

import com.aegis.events.Topics;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Tracks order-accepted partition ownership for REBUILD failover.
 *
 * On assignment it records the committed offset (records below it are replayed without
 * re-emitting executions), seeks the partition back to offset 0 and bumps the partition's
 * generation. Revocation also bumps the generation. Workers compare a task's generation with
 * the current one to drop stale tasks and to clear an order book before replaying into it.
 */
@Slf4j
@Component
public class PartitionRebuildTracker implements ConsumerAwareRebalanceListener {

    private final Map<Integer, Long> liveSwitchOffsets = new ConcurrentHashMap<>();
    private final Map<Integer, AtomicLong> partitionGenerations = new ConcurrentHashMap<>();

    @Value("${node.id:node-3a}")
    private String nodeId;

    @Override
    public void onPartitionsRevokedBeforeCommit(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        invalidate(partitions);
    }

    @Override
    public void onPartitionsLost(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        invalidate(partitions);
    }

    @Override
    public void onPartitionsAssigned(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        for (TopicPartition tp : partitions) {
            if (Topics.ORDER_ACCEPTED.equals(tp.topic())) {
                var committed = consumer.committed(Set.of(tp)).get(tp);
                long committedOffset = (committed != null) ? committed.offset() : 0L;
                liveSwitchOffsets.put(tp.partition(), committedOffset);
                generationOf(tp.partition()).incrementAndGet();

                // Seek to offset 0 to enter REBUILD mode on partition takeover
                consumer.seekToBeginning(List.of(tp));
                log.info("[{}] Assigned partition {} -> entering REBUILD mode up to committed offset {}",
                        nodeId, tp.partition(), committedOffset);
            }
        }
    }

    /** Records below this offset were already processed by a previous owner: rebuild only. */
    public boolean isRebuildRecord(int partition, long offset) {
        return offset < liveSwitchOffsets.getOrDefault(partition, 0L);
    }

    public long currentGeneration(int partition) {
        return generationOf(partition).get();
    }

    private void invalidate(Collection<TopicPartition> partitions) {
        for (TopicPartition tp : partitions) {
            if (Topics.ORDER_ACCEPTED.equals(tp.topic())) {
                generationOf(tp.partition()).incrementAndGet();
            }
        }
    }

    private AtomicLong generationOf(int partition) {
        return partitionGenerations.computeIfAbsent(partition, p -> new AtomicLong());
    }
}
