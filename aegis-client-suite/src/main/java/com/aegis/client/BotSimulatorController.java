package com.aegis.client;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.Schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Traffic and attack simulators (compliance officers only). Every order goes through the API
 * gateway (Node-0) with the bot's own access token, exactly like a real client, so the attacks
 * exercise authentication, ingestion, the wallet, matching and surveillance.
 */
@Tag(name = "Simulator", description = "Bot traders and attack scenarios (role OFFICER); every order goes through the "
        + "gateway with the bot's own token")
@RestController
@RequestMapping("/simulator")
@RequiredArgsConstructor
public class BotSimulatorController {

    public record ManualOrder(@Schema(example = "spoofer-bot") String userId,
                              @Schema(example = "AAPL") String ticker,
                              @Schema(example = "BUY", allowableValues = {"BUY", "SELL"}) String side,
                              @Schema(example = "180.00") BigDecimal price,
                              @Schema(example = "1") int quantity) {}

    private final BotFleet bots;
    private final ObjectMapper objectMapper;

    @Operation(summary = "Normal trading", description = "Role: OFFICER. trader-1 and trader-2 cross AAPL, NVDA and TSLA.")
    @PostMapping("/normal-trades")
    public Map<String, Object> runNormalTrades() {
        List<Integer> statuses = new ArrayList<>();
        statuses.add(bots.submitOrder("trader-1", "AAPL", "BUY", new BigDecimal("185.00"), 20).status());
        statuses.add(bots.submitOrder("trader-2", "AAPL", "SELL", new BigDecimal("185.00"), 20).status());
        statuses.add(bots.submitOrder("trader-1", "NVDA", "BUY", new BigDecimal("130.00"), 15).status());
        statuses.add(bots.submitOrder("trader-2", "NVDA", "SELL", new BigDecimal("130.00"), 15).status());
        statuses.add(bots.submitOrder("trader-1", "TSLA", "BUY", new BigDecimal("250.00"), 10).status());
        statuses.add(bots.submitOrder("trader-2", "TSLA", "SELL", new BigDecimal("250.00"), 10).status());
        return Map.of("scenario", "NORMAL_TRADES", "httpStatuses", statuses);
    }

    /** Spoofing: large bids well below the market to fake demand, cancelled before they can fill. */
    @Operation(summary = "Spoofing attack",
            description = "Role: OFFICER. spoofer-bot rests 5 large AAPL bids below the market, then cancels them.")
    @PostMapping("/attack/spoofing")
    public Map<String, Object> runSpoofingAttack() throws InterruptedException {
        List<String> orderIds = new ArrayList<>();
        List<Integer> statuses = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            GatewayClient.Response res = bots.submitOrder("spoofer-bot", "AAPL", "BUY", new BigDecimal("170.00"), 100);
            statuses.add(res.status());
            String orderId = field(res, "orderId");
            if (orderId != null) {
                orderIds.add(orderId);
            }
        }
        // Give the wallet and the matching engine a moment to rest the orders in the book
        Thread.sleep(800);
        for (String id : orderIds) {
            statuses.add(bots.cancelOrder("spoofer-bot", id, "AAPL").status());
        }
        return Map.of("scenario", "SPOOFING_ATTACK", "placedAndCancelled", orderIds, "httpStatuses", statuses);
    }

    /** Wash trading: two colluding accounts repeatedly trade the same shares back and forth. */
    @Operation(summary = "Wash-trade ring", description = "Role: OFFICER. wash-bot-a and wash-bot-b trade MSFT back and forth.")
    @PostMapping("/attack/wash-trading")
    public Map<String, Object> runWashTradingRing() {
        List<Integer> statuses = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            statuses.add(bots.submitOrder("wash-bot-a", "MSFT", "BUY", new BigDecimal("420.00"), 10).status());
            statuses.add(bots.submitOrder("wash-bot-b", "MSFT", "SELL", new BigDecimal("420.00"), 10).status());
            statuses.add(bots.submitOrder("wash-bot-b", "MSFT", "BUY", new BigDecimal("420.00"), 10).status());
            statuses.add(bots.submitOrder("wash-bot-a", "MSFT", "SELL", new BigDecimal("420.00"), 10).status());
        }
        return Map.of("scenario", "WASH_TRADING_RING", "pair", "wash-bot-a <-> wash-bot-b", "httpStatuses", statuses);
    }

    /**
     * Order flooding: 30 orders fired concurrently so they land within the same second.
     * Sent one by one they could straddle a second boundary and stay under the threshold of 10/s.
     */
    @Operation(summary = "Order flood", description = "Role: OFFICER. flood-bot sends 30 GOOGL orders within one second.")
    @PostMapping("/attack/flood")
    public Map<String, Object> runOrderFloodAttack() {
        Map<Integer, Integer> statusCounts = new LinkedHashMap<>();
        // The first order also signs the bot in, so the other 29 really leave within the same second
        statusCounts.merge(bots.submitOrder("flood-bot", "GOOGL", "BUY", new BigDecimal("175.00"), 1).status(), 1, Integer::sum);
        try (ExecutorService pool = Executors.newFixedThreadPool(10)) {
            List<CompletableFuture<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 29; i++) {
                futures.add(CompletableFuture.supplyAsync(() ->
                        bots.submitOrder("flood-bot", "GOOGL", "BUY", new BigDecimal("175.00"), 1).status(), pool));
            }
            futures.forEach(f -> statusCounts.merge(f.join(), 1, Integer::sum));
        }
        return Map.of("scenario", "ORDER_FLOOD", "ordersSent", 30, "httpStatusCounts", statusCounts);
    }

    /** Submits one order as a bot and returns the gateway's answer as-is (e.g. 403 for a frozen account). */
    @Operation(summary = "One order as a bot",
            description = "Role: OFFICER. Returns the gateway's real answer, e.g. 403 for a frozen bot.")
    @PostMapping("/order")
    public ResponseEntity<String> submitManualOrder(@RequestBody ManualOrder order) {
        if (order.userId() == null || !bots.isBot(order.userId())) {
            return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON)
                    .body("{\"error\":\"userId must be one of " + String.join(", ", BotFleet.BOTS) + "\"}");
        }
        GatewayClient.Response res = bots.submitOrder(
                order.userId(), order.ticker(), order.side(), order.price(), order.quantity());
        return ResponseEntity.status(res.status()).contentType(MediaType.APPLICATION_JSON).body(res.body());
    }

    private String field(GatewayClient.Response res, String name) {
        if (!res.ok()) return null;
        try {
            JsonNode node = objectMapper.readTree(res.body()).get(name);
            return node == null ? null : node.asText();
        } catch (Exception e) {
            return null;
        }
    }
}
