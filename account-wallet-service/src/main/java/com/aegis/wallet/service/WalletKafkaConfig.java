package com.aegis.wallet.service;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.TransactionException;
import org.springframework.util.backoff.FixedBackOff;

import java.sql.SQLException;

/**
 * The ledger must never skip an event. Spring Kafka's default error handler retries a failing
 * record 10 times in a row and then skips it: while PostgreSQL is down that would silently drop an
 * order request or a trade settlement.
 *
 * <p>Here a database error keeps the same record retrying every 2 seconds until PostgreSQL is
 * back. The consumer stays on that record, so the order of events is kept and nothing is lost.
 * Any other error (for example an unreadable record) is still skipped after 3 attempts, so one bad
 * message can't block the ledger forever. Spring Boot applies this handler to the wallet's listeners.
 */
@Configuration
public class WalletKafkaConfig {

    static final long DB_RETRY_INTERVAL_MS = 2_000;

    @Bean
    DefaultErrorHandler walletErrorHandler() {
        DefaultErrorHandler handler = new DefaultErrorHandler(new FixedBackOff(1_000L, 2L));
        handler.setBackOffFunction((record, ex) -> isDatabaseUnavailable(ex)
                ? new FixedBackOff(DB_RETRY_INTERVAL_MS, FixedBackOff.UNLIMITED_ATTEMPTS)
                : null); // null: use the default back-off above
        return handler;
    }

    static boolean isDatabaseUnavailable(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof DataAccessException || t instanceof TransactionException || t instanceof SQLException) {
                return true;
            }
        }
        return false;
    }
}
