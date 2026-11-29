package com.aegis.matching.pipeline;

import com.aegis.events.TickerPartitioner;
import com.aegis.matching.book.OrderBook;
import com.aegis.matching.enforcement.TickerHaltRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which order-accepted partitions this matching node owns right now, whether it is still
 * replaying them (REBUILD) or matching new orders (LIVE), and the depth of its order books. The
 * dashboard polls all three matching nodes to show failover as it happens.
 */
@RestController
@RequestMapping("/api/matching")
@RequiredArgsConstructor
public class MatchingStatusController {

    public record PartitionStatus(int partition, List<String> tickers, String state,
                                  long liveSwitchOffset, long processedOffset) {}

    public record BookStatus(String ticker, int partition, int bids, int asks,
                             BigDecimal bestBid, BigDecimal bestAsk, int queueDepth, boolean halted) {}

    private final PartitionRebuildTracker tracker;
    private final MatchingNodePipeline pipeline;
    private final TickerHaltRegistry haltRegistry;

    @Value("${node.id:node-3a}")
    private String nodeId;

    @GetMapping("/status")
    public Map<String, Object> status() {
        List<PartitionStatus> partitions = new ArrayList<>();
        List<BookStatus> books = new ArrayList<>();
        for (int p : tracker.ownedPartitions().stream().sorted().toList()) {
            final int partition = p;
            List<String> tickers = TickerPartitioner.LISTED_TICKERS.stream()
                    .filter(t -> TickerPartitioner.partitionForTicker(t) == partition)
                    .toList();
            partitions.add(new PartitionStatus(p, tickers, tracker.stateOf(p),
                    tracker.liveSwitchOffset(p), tracker.processedOffset(p)));
            for (String ticker : tickers) {
                OrderBook book = pipeline.book(ticker).orElse(null);
                books.add(new BookStatus(ticker, p,
                        book == null ? 0 : book.getBidCount(),
                        book == null ? 0 : book.getAskCount(),
                        book == null ? null : book.getBestBidPrice().orElse(null),
                        book == null ? null : book.getBestAskPrice().orElse(null),
                        pipeline.getQueueDepth(ticker),
                        haltRegistry.isHalted(ticker)));
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("nodeId", nodeId);
        body.put("partitions", partitions);
        body.put("books", books);
        return body;
    }
}
