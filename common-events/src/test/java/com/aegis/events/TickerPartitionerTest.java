package com.aegis.events;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TickerPartitionerTest {

    @Test
    void mapsTickersLikeTheArchitectureDiagram() {
        assertEquals(0, TickerPartitioner.partitionForTicker("AAPL"));
        assertEquals(0, TickerPartitioner.partitionForTicker("msft"));
        assertEquals(1, TickerPartitioner.partitionForTicker("GOOGL"));
        assertEquals(1, TickerPartitioner.partitionForTicker("NVDA"));
        assertEquals(2, TickerPartitioner.partitionForTicker("TSLA"));
        assertEquals(2, TickerPartitioner.partitionForTicker("AMD"));
    }

    @Test
    void unknownTickersStayInRangeAndAreStable() {
        for (String t : new String[]{"IBM", "ORCL", "ZZZZZZ", "polygenelubricants"}) {
            int p = TickerPartitioner.partitionForTicker(t);
            assertTrue(p >= 0 && p < TickerPartitioner.PARTITIONS, t + " -> " + p);
            assertEquals(p, TickerPartitioner.partitionForTicker(t));
        }
    }
}
