package com.aegis.events;

/**
 * Standard topic constants for the distributed AegisExchange Redpanda event bus.
 */
public final class Topics {
    private Topics() {}

    /**
     * Inbound order submission/cancellation intents dispatched by Edge Ingestion nodes.
     * Partition Key: userId (guarantees per-trader sequential processing).
     */
    public static final String ORDER_REQUESTS     = "order-requests";

    /**
     * Orders validated against ledger balances and reserved in PostgreSQL SSOT.
     * Partition Key: ticker (guarantees deterministic single-partition matching per symbol).
     */
    public static final String ORDER_ACCEPTED     = "order-accepted";

    /**
     * Orders rejected during balance reservation, validation, or risk checks.
     * Partition Key: userId.
     */
    public static final String ORDER_REJECTED     = "order-rejected";

    /**
     * Matched trades and cancelled orders emitted by the Matching Engine.
     * Partition Key: ticker. Deterministic tradeId format: {partition}-{offset}-{seq}.
     */
    public static final String EXECUTION_EVENTS   = "execution-events";

    /**
     * Administrative SecOps sanctions (account freezes, throttling, ticker halts).
     * Partition Key: targetId (accountId or ticker).
     */
    public static final String ENFORCEMENT_EVENTS = "enforcement-events";
}
