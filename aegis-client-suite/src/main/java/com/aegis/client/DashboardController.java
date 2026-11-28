package com.aegis.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Same-origin backend for the dashboard page: it forwards to the gateway and the agent so the
 * browser never needs CORS or to know internal host names (node-0, LAN IPs, ...).
 */
@RestController
@RequestMapping("/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Map<String, String> REVERSAL = Map.of(
            "FREEZE_ACCOUNT", "UNFREEZE_ACCOUNT",
            "THROTTLE_TRADER", "UNTHROTTLE_TRADER",
            "HALT_TICKER", "RESUME_TICKER");

    private final GatewayClient gateway;
    private final ObjectMapper objectMapper;

    @GetMapping("/quotes")
    public ResponseEntity<String> quotes() {
        return relay(gateway.gateway(HttpMethod.GET, "/api/market/quotes"));
    }

    @GetMapping("/alerts")
    public ResponseEntity<String> alerts() {
        return relay(gateway.gateway(HttpMethod.GET, "/api/surveillance/alerts"));
    }

    @GetMapping("/proposals")
    public ResponseEntity<String> proposals() {
        return relay(gateway.gateway(HttpMethod.GET, "/proposals"));
    }

    @PostMapping("/proposals/{id}/approve")
    public ResponseEntity<String> approve(@PathVariable String id) {
        if (!SAFE_ID.matcher(id).matches()) {
            return ResponseEntity.badRequest().body("{\"error\":\"invalid proposal id\"}");
        }
        return relay(gateway.gateway(HttpMethod.POST, "/proposals/" + id + "/approve"));
    }

    @GetMapping("/accounts/{userId}")
    public ResponseEntity<String> account(@PathVariable String userId) {
        if (!SAFE_ID.matcher(userId).matches()) {
            return ResponseEntity.badRequest().body("{\"error\":\"invalid userId\"}");
        }
        return relay(gateway.gateway(HttpMethod.GET, "/api/accounts/me?userId=" + userId));
    }

    @PostMapping("/audit")
    public ResponseEntity<String> triggerAudit() {
        return relay(gateway.agent(HttpMethod.POST, "/api/agent/audit"));
    }

    /** Operator lifts an approved sanction: files the reversal and approves it in one step. */
    @PostMapping("/sanctions/lift")
    public ResponseEntity<String> lift(@RequestParam String targetId, @RequestParam String actionType)
            throws JsonProcessingException {
        String reversal = REVERSAL.get(actionType);
        if (reversal == null || !SAFE_ID.matcher(targetId).matches()) {
            return ResponseEntity.badRequest().body("{\"error\":\"invalid sanction\"}");
        }
        GatewayClient.Response filed = gateway.post("/proposals", Map.of(
                "targetId", targetId,
                "actionType", reversal,
                "reason", "Lifted by the operator from the dashboard"));
        if (!filed.ok()) return relay(filed);
        String proposalId = objectMapper.readTree(filed.body()).path("proposalId").asText();
        return relay(gateway.gateway(HttpMethod.POST, "/proposals/" + proposalId + "/approve"));
    }

    private static ResponseEntity<String> relay(GatewayClient.Response res) {
        return ResponseEntity.status(res.status()).contentType(MediaType.APPLICATION_JSON).body(res.body());
    }
}
