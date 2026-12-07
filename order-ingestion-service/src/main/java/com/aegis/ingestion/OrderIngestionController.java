package com.aegis.ingestion;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

import com.aegis.events.MessageEnvelope;
import com.aegis.events.OrderPayload;
import com.aegis.events.TickerPartitioner;
import com.aegis.events.Topics;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Tag(name = "Orders", description = "Place and cancel limit orders (role TRADER, on your own account only)")
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderIngestionController {

    @Schema(description = "A limit order. It is placed for the signed-in trader (the token's subject).")
    public record OrderRequest(
            @Schema(example = "AAPL", description = "AAPL, MSFT, GOOGL, NVDA, TSLA or AMD") String ticker,
            @Schema(example = "BUY", allowableValues = {"BUY", "SELL"}) String side,
            @Schema(example = "185.00", description = "Limit price, > 0") BigDecimal price,
            @Schema(example = "10", description = "Number of shares, > 0") int quantity,
            @Schema(description = "Optional; if given it must be the signed-in trader", nullable = true) String userId) {}

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final EnforcementCacheService enforcementCache;

    @Value("${node.id:node-1a}")
    private String nodeId;

    /**
     * Places an order for the signed-in trader. The userId is the token's subject; a body that
     * names another trader is refused, so nobody can trade on someone else's account.
     */
    @Operation(summary = "Place a limit order",
            description = "Role: TRADER. The order is placed for the token's subject; a body naming another trader "
                    + "gets 403. Checks the syntax and the listed stocks, then the sanctions cache. Accepted orders are "
                    + "published to the order-requests topic (key = userId); the wallet (Node-2) then reserves cash or "
                    + "shares, or rejects the order (see GET /api/accounts/me/orders).")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "Accepted for validation: orderId and the node that handled it"),
            @ApiResponse(responseCode = "400", description = "Invalid order or unknown stock"),
            @ApiResponse(responseCode = "403", description = "Account frozen by SecOps, the order names another trader, or the role is not TRADER"),
            @ApiResponse(responseCode = "429", description = "Rate limit exceeded (throttled trader)"),
            @ApiResponse(responseCode = "503", description = "Trading halted for the stock, this node is still loading the sanctions, or the event bus is unavailable: nothing was recorded, try again")})
    @PostMapping
    public ResponseEntity<Map<String, Object>> submitNewOrder(@RequestBody OrderRequest body, Authentication auth) {
        String userId = auth.getName();
        if (body.userId() != null && !body.userId().isBlank() && !body.userId().equals(userId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Forbidden: " + userId + " may not place orders for " + body.userId()));
        }
        if (body.ticker() == null || body.side() == null
                || !("BUY".equalsIgnoreCase(body.side()) || "SELL".equalsIgnoreCase(body.side()))
                || body.price() == null || body.price().compareTo(BigDecimal.ZERO) <= 0
                || body.quantity() <= 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid order payload syntax"));
        }
        if (!TickerPartitioner.LISTED_TICKERS.contains(body.ticker().toUpperCase())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Unknown ticker " + body.ticker()
                    + "; listed: " + TickerPartitioner.LISTED_TICKERS));
        }
        OrderPayload request = new OrderPayload(null, userId, body.ticker(), body.side(), "NEW",
                body.price(), body.quantity(), null);

        if (!enforcementCache.isReady()) {
            // 503: nothing was recorded, so the client can simply try again. (Nginx fails over to the
            // other ingestion node only when this one can't be reached; it never resends a POST.)
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Ingestion node " + nodeId + " is still loading enforcement state"));
        }

        if (enforcementCache.isAccountFrozen(request.userId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Account is frozen by SecOps Enforcement: " + request.userId()));
        }

        if (enforcementCache.isTickerHalted(request.ticker())) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Trading halted for ticker: " + request.ticker()));
        }

        if (!enforcementCache.checkRateLimitAllowed(request.userId())) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Rate limit exceeded for trader: " + request.userId()));
        }

        String orderId = "ord-" + UUID.randomUUID().toString().substring(0, 8);
        OrderPayload normalized = new OrderPayload(
                orderId,
                request.userId(),
                request.ticker().toUpperCase(),
                request.side().toUpperCase(),
                "NEW",
                request.price(),
                request.quantity(),
                null
        );

        MessageEnvelope<OrderPayload> envelope = MessageEnvelope.wrap(
                "COMMAND",
                "OrderRequested",
                Topics.ORDER_REQUESTS,
                normalized.userId(), // Key = userId (serializes requests per user)
                nodeId,
                orderId,
                normalized
        );

        if (!publish(normalized.userId(), envelope)) {
            return busUnavailable("order");
        }

        return ResponseEntity.accepted().body(Map.of(
                "status", "ACCEPTED_FOR_VALIDATION",
                "orderId", orderId,
                "handledByNode", nodeId
        ));
    }

    /** Cancels one of the signed-in trader's orders (the wallet checks that the order is theirs). */
    @Operation(summary = "Cancel one of your orders",
            description = "Role: TRADER. 202 means the cancel was requested: the wallet checks that the order is "
                    + "yours and still open, the matching node removes it from the book, and the wallet releases the "
                    + "reserved cash or shares. userId is optional and must be your own.")
    @DeleteMapping("/{orderId}")
    public ResponseEntity<Map<String, Object>> cancelOrder(
            @PathVariable String orderId,
            @RequestParam(required = false) String userId,
            @RequestParam String ticker,
            Authentication auth) {
        if (userId != null && !userId.isBlank() && !userId.equals(auth.getName())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Forbidden: " + auth.getName() + " may not cancel orders of " + userId));
        }
        userId = auth.getName();

        OrderPayload cancelPayload = new OrderPayload(
                orderId,
                userId,
                ticker.toUpperCase(),
                "BUY",
                "CANCEL",
                BigDecimal.ZERO,
                0,
                null
        );

        MessageEnvelope<OrderPayload> envelope = MessageEnvelope.wrap(
                "COMMAND",
                "OrderRequested",
                Topics.ORDER_REQUESTS,
                userId,
                nodeId,
                orderId,
                cancelPayload
        );

        if (!publish(userId, envelope)) {
            return busUnavailable("cancel");
        }

        return ResponseEntity.accepted().body(Map.of(
                "status", "CANCEL_REQUESTED",
                "orderId", orderId,
                "handledByNode", nodeId
        ));
    }

    /**
     * Publishes to order-requests and waits until the broker confirmed it, so a 202 means the
     * request is safely on the event log. The producer's delivery timeout (4 s) is shorter than
     * this wait, so a failure here is final and a retry by the client can't create a duplicate.
     */
    private boolean publish(String key, MessageEnvelope<OrderPayload> envelope) {
        try {
            kafkaTemplate.send(Topics.ORDER_REQUESTS, key, envelope).get(5, TimeUnit.SECONDS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            return false;
        }
    }

    /** 503: nothing was recorded; the client can try again once the event bus is back. */
    private ResponseEntity<Map<String, Object>> busUnavailable(String what) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                "error", "Event bus unavailable: the " + what + " was not accepted, nothing was recorded. Try again shortly.",
                "handledByNode", nodeId));
    }
}
