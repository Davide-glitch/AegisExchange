package com.aegis.ingestion;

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

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderIngestionController {

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final EnforcementCacheService enforcementCache;

    @Value("${node.id:node-1a}")
    private String nodeId;

    /**
     * Places an order for the signed-in trader. The userId is the token's subject; a body that
     * names another trader is refused, so nobody can trade on someone else's account.
     */
    @PostMapping
    public ResponseEntity<Map<String, Object>> submitNewOrder(@RequestBody OrderPayload body, Authentication auth) {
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
            // 503 makes the Nginx gateway retry the other ingestion node (proxy_next_upstream)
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

        kafkaTemplate.send(Topics.ORDER_REQUESTS, normalized.userId(), envelope);

        return ResponseEntity.accepted().body(Map.of(
                "status", "ACCEPTED_FOR_VALIDATION",
                "orderId", orderId,
                "handledByNode", nodeId
        ));
    }

    /** Cancels one of the signed-in trader's orders (the wallet checks that the order is theirs). */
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

        kafkaTemplate.send(Topics.ORDER_REQUESTS, userId, envelope);

        return ResponseEntity.accepted().body(Map.of(
                "status", "CANCEL_REQUESTED",
                "orderId", orderId,
                "handledByNode", nodeId
        ));
    }
}
