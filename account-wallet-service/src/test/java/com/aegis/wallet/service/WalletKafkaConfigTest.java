package com.aegis.wallet.service;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

import java.sql.SQLTransientConnectionException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Database errors make the wallet wait for PostgreSQL instead of skipping the event. */
class WalletKafkaConfigTest {

    @Test
    void databaseOutagesAreRecognisedAnywhereInTheCauseChain() {
        assertTrue(WalletKafkaConfig.isDatabaseUnavailable(new CannotCreateTransactionException("no connection")));
        assertTrue(WalletKafkaConfig.isDatabaseUnavailable(new DataAccessResourceFailureException("down")));
        assertTrue(WalletKafkaConfig.isDatabaseUnavailable(
                new RuntimeException("listener failed", new SQLTransientConnectionException("refused"))));
    }

    @Test
    void otherErrorsAreNotTreatedAsAnOutage() {
        assertFalse(WalletKafkaConfig.isDatabaseUnavailable(new IllegalArgumentException("unreadable record")));
    }
}
