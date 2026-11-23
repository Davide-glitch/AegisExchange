package com.aegis.matching.pipeline;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;

/**
 * Lives outside MatchingNodePipeline on purpose: the @KafkaListener post-processor resolves this
 * factory while the pipeline bean is still being created, so declaring it as a @Bean method on
 * the pipeline itself is a circular reference and the context fails to start.
 */
@Configuration
public class MatchingKafkaConfig {

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, Object> matchingKafkaListenerContainerFactory(
            ConsumerFactory<String, Object> consumerFactory, PartitionRebuildTracker rebuildTracker) {
        ConcurrentKafkaListenerContainerFactory<String, Object> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        // Offsets are committed only when the worker thread acknowledges a record. asyncAcks lets
        // workers for different tickers on the same partition acknowledge out of order; the
        // container commits each partition only up to its first unacknowledged record.
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL);
        factory.getContainerProperties().setAsyncAcks(true);
        factory.getContainerProperties().setConsumerRebalanceListener(rebuildTracker);
        return factory;
    }
}
