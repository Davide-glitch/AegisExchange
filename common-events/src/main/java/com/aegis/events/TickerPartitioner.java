package com.aegis.events;

import java.util.List;

/**
 * Deterministic ticker-to-partition routing for order-accepted and execution-events, matching
 * the architecture diagram: partition 0 = AAPL, MSFT; 1 = GOOGL, NVDA; 2 = TSLA, AMD.
 *
 * Kafka's default key hash would also keep each ticker on one partition, but not in the pairs
 * the diagram shows. Requires the topics to have {@link #PARTITIONS} partitions, and fresh topics
 * when switching an existing deployment from key hashing, since a ticker's history must stay on
 * one partition for the matching engine's REBUILD replay.
 *
 * Which matching node consumes which partition is still decided by the consumer-group coordinator.
 */
public final class TickerPartitioner {

    public static final int PARTITIONS = 3;

    /** The stocks listed on the exchange, in partition order. */
    public static final List<String> LISTED_TICKERS = List.of("AAPL", "MSFT", "GOOGL", "NVDA", "TSLA", "AMD");

    private TickerPartitioner() {}

    public static int partitionForTicker(String ticker) {
        if (ticker == null) return 0;
        return switch (ticker.toUpperCase()) {
            case "AAPL", "MSFT" -> 0;
            case "GOOGL", "NVDA" -> 1;
            case "TSLA", "AMD" -> 2;
            // floorMod, not Math.abs(hashCode()) % n: abs(Integer.MIN_VALUE) is negative
            default -> Math.floorMod(ticker.toUpperCase().hashCode(), PARTITIONS);
        };
    }
}
