package com.aegis.wallet.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "outbox_events")
@Data
@NoArgsConstructor
public class OutboxEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String topic;
    private Integer kafkaPartition;
    private String messageKey;
    @Column(columnDefinition = "text")
    private String payload;           // MessageEnvelope serialized as JSON
    private Instant createdAt;
    private Instant publishedAt;      // null until the relay delivered it

    public OutboxEvent(String topic, Integer kafkaPartition, String messageKey, String payload) {
        this.topic = topic;
        this.kafkaPartition = kafkaPartition;
        this.messageKey = messageKey;
        this.payload = payload;
        this.createdAt = Instant.now();
    }
}
