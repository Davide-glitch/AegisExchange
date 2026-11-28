package com.aegis.matching.book;

import com.aegis.events.ExecutionPayload;
import com.aegis.events.OrderPayload;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OrderBookTest {

    private static OrderPayload order(String id, String user, String side, String price, int qty) {
        return new OrderPayload(id, user, "AAPL", side, "NEW", new BigDecimal(price), qty, null);
    }

    private static OrderPayload cancel(String id, String user) {
        return new OrderPayload(id, user, "AAPL", "BUY", "CANCEL", BigDecimal.ZERO, 0, null);
    }

    @Test
    void tradesAtTheRestingPriceAndKeepsTheRemainder() {
        OrderBook book = new OrderBook("AAPL");
        assertTrue(book.processOrder(order("s1", "seller", "SELL", "150", 100), 0, 0).isEmpty());

        List<ExecutionPayload> fills = book.processOrder(order("b1", "buyer", "BUY", "155", 60), 0, 1);

        assertEquals(1, fills.size());
        ExecutionPayload fill = fills.get(0);
        assertEquals(new BigDecimal("150"), fill.price());   // maker's price, not 155
        assertEquals(60, fill.quantity());
        assertEquals("0-1-1", fill.tradeId());                // deterministic partition-offset-seq
        assertEquals(1, book.getAskCount());                  // 40 shares still resting
        assertEquals(0, book.getBidCount());
    }

    @Test
    void respectsPriceThenTimePriority() {
        OrderBook book = new OrderBook("AAPL");
        book.processOrder(order("s1", "a", "SELL", "151", 10), 0, 0);
        book.processOrder(order("s2", "b", "SELL", "150", 10), 0, 1);
        book.processOrder(order("s3", "c", "SELL", "150", 10), 0, 2);

        List<ExecutionPayload> fills = book.processOrder(order("b1", "x", "BUY", "151", 25), 0, 3);

        // best price first (150), oldest first among equal prices (s2 before s3), then 151
        assertEquals(List.of("s2", "s3", "s1"), fills.stream().map(ExecutionPayload::sellOrderId).toList());
        assertEquals(List.of(10, 10, 5), fills.stream().map(ExecutionPayload::quantity).toList());
    }

    @Test
    void cancelReleasesTheRemainingQuantity() {
        OrderBook book = new OrderBook("AAPL");
        book.processOrder(order("b1", "buyer", "BUY", "100", 10), 0, 0);

        List<ExecutionPayload> result = book.processOrder(cancel("b1", "buyer"), 0, 1);

        assertEquals(1, result.size());
        assertEquals("OrderCancelled", result.get(0).executionType());
        assertEquals(10, result.get(0).quantity());
        assertEquals(0, book.getTotalActiveOrders());
    }

    @Test
    void cancellingAnUnknownOrderDoesNothing() {
        OrderBook book = new OrderBook("AAPL");
        assertTrue(book.processOrder(cancel("nope", "x"), 0, 0).isEmpty());
    }
}
