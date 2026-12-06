package com.aegis.client;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.Schema;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The trading desk of a signed-in trader. Everything is sent with the trader's own token, so the
 * gateway's nodes decide what this trader may do; Node-9 adds no privileges.
 */
@Tag(name = "Trading desk", description = "The signed-in trader's own account (role TRADER)")
@RestController
@RequestMapping("/dashboard/me")
@RequiredArgsConstructor
public class TraderDeskController {

    public record OrderTicket(@Schema(example = "AAPL") String ticker,
                              @Schema(example = "BUY", allowableValues = {"BUY", "SELL"}) String side,
                              @Schema(example = "185.00") BigDecimal price,
                              @Schema(example = "10") int quantity) {}

    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final GatewayClient gateway;

    @Operation(summary = "My wallet", description = "Role: TRADER. Your balances and holdings from Node-2.")
    @GetMapping("/account")
    public ResponseEntity<String> account(@AuthenticationPrincipal Jwt jwt) {
        return relay(gateway.gateway(HttpMethod.GET, "/api/accounts/me", null, jwt.getTokenValue()));
    }

    @Operation(summary = "My orders", description = "Role: TRADER. Your 50 most recent orders.")
    @GetMapping("/orders")
    public ResponseEntity<String> orders(@AuthenticationPrincipal Jwt jwt) {
        return relay(gateway.gateway(HttpMethod.GET, "/api/accounts/me/orders", null, jwt.getTokenValue()));
    }

    @Operation(summary = "Place an order", description = "Role: TRADER. Sent to the gateway with your own token.")
    @PostMapping("/orders")
    public ResponseEntity<String> placeOrder(@RequestBody OrderTicket ticket, @AuthenticationPrincipal Jwt jwt) {
        return relay(gateway.gateway(HttpMethod.POST, "/api/orders", ticket, jwt.getTokenValue()));
    }

    @Operation(summary = "Cancel an order", description = "Role: TRADER. ticker is the order's stock.")
    @DeleteMapping("/orders/{orderId}")
    public ResponseEntity<String> cancelOrder(@PathVariable String orderId, @RequestParam String ticker,
                                              @AuthenticationPrincipal Jwt jwt) {
        if (!SAFE_ID.matcher(orderId).matches() || !SAFE_ID.matcher(ticker).matches()) {
            return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"invalid order\"}");
        }
        return relay(gateway.gateway(HttpMethod.DELETE, "/api/orders/" + orderId + "?ticker=" + ticker,
                null, jwt.getTokenValue()));
    }

    @Operation(summary = "Add funds", description = "Role: TRADER. Body: {\"amount\": 10000.00}.")
    @PostMapping("/deposit")
    public ResponseEntity<String> deposit(@RequestBody Map<String, BigDecimal> body, @AuthenticationPrincipal Jwt jwt) {
        BigDecimal amount = body == null ? null : body.get("amount");
        if (amount == null) {
            return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"amount is required\"}");
        }
        return relay(gateway.gateway(HttpMethod.POST, "/api/accounts/" + jwt.getSubject() + "/deposit?amount="
                + amount.toPlainString(), null, jwt.getTokenValue()));
    }

    private static ResponseEntity<String> relay(GatewayClient.Response res) {
        return ResponseEntity.status(res.status()).contentType(MediaType.APPLICATION_JSON).body(res.body());
    }
}
