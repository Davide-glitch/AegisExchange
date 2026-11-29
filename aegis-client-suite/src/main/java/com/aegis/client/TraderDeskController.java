package com.aegis.client;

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
@RestController
@RequestMapping("/dashboard/me")
@RequiredArgsConstructor
public class TraderDeskController {

    public record OrderTicket(String ticker, String side, BigDecimal price, int quantity) {}

    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final GatewayClient gateway;

    @GetMapping("/account")
    public ResponseEntity<String> account(@AuthenticationPrincipal Jwt jwt) {
        return relay(gateway.gateway(HttpMethod.GET, "/api/accounts/me", null, jwt.getTokenValue()));
    }

    @GetMapping("/orders")
    public ResponseEntity<String> orders(@AuthenticationPrincipal Jwt jwt) {
        return relay(gateway.gateway(HttpMethod.GET, "/api/accounts/me/orders", null, jwt.getTokenValue()));
    }

    @PostMapping("/orders")
    public ResponseEntity<String> placeOrder(@RequestBody OrderTicket ticket, @AuthenticationPrincipal Jwt jwt) {
        return relay(gateway.gateway(HttpMethod.POST, "/api/orders", ticket, jwt.getTokenValue()));
    }

    @DeleteMapping("/orders/{orderId}")
    public ResponseEntity<String> cancelOrder(@PathVariable String orderId, @RequestParam String ticker,
                                              @AuthenticationPrincipal Jwt jwt) {
        if (!SAFE_ID.matcher(orderId).matches() || !SAFE_ID.matcher(ticker).matches()) {
            return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"invalid order\"}");
        }
        return relay(gateway.gateway(HttpMethod.DELETE, "/api/orders/" + orderId + "?ticker=" + ticker,
                null, jwt.getTokenValue()));
    }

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
