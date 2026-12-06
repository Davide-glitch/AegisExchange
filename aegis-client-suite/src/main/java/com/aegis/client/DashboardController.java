package com.aegis.client;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Same-origin backend for the compliance officer's console: it forwards to the gateway and the
 * agent with the officer's own token, so the browser never needs CORS, internal host names (LAN
 * IPs) or the token itself. The officer-only rule is checked here and again by every node.
 */
@Tag(name = "Compliance console", description = "The officer's view (role OFFICER), forwarded with the officer's own token")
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
    private final ClusterMonitor cluster;
    private final ObjectMapper objectMapper;

    /** Public market data: no token needed. */
    @Operation(summary = "Live quotes", description = "Public. Node-4's quotes through the gateway.")
    @SecurityRequirements
    @GetMapping("/quotes")
    public ResponseEntity<String> quotes() {
        return relay(gateway.gateway(HttpMethod.GET, "/api/market/quotes", null, null));
    }

    /** TCP health of every node and of the infrastructure (any signed-in user). */
    @Operation(summary = "Health of every node",
            description = "Any signed-in role. TCP probe (400 ms) of every node, Redpanda and PostgreSQL, with latency.")
    @GetMapping("/cluster")
    public List<ClusterMonitor.NodeStatus> clusterHealth() {
        return cluster.nodes();
    }

    /** Partition ownership and state (REBUILD/LIVE) reported by each matching node. */
    @Operation(summary = "Partition ownership", description = "Role: OFFICER. The status of each matching node.")
    @GetMapping("/matching")
    public List<Map<String, Object>> matching(@AuthenticationPrincipal Jwt jwt) {
        return cluster.matchingStatus(jwt.getTokenValue());
    }

    @Operation(summary = "Surveillance alerts", description = "Role: OFFICER. Node-5's alerts through the gateway.")
    @GetMapping("/alerts")
    public ResponseEntity<String> alerts(@AuthenticationPrincipal Jwt jwt) {
        return relay(gateway.gateway(HttpMethod.GET, "/api/surveillance/alerts", null, jwt.getTokenValue()));
    }

    @Operation(summary = "Enforcement proposals", description = "Role: OFFICER. Node-6's proposals through the gateway.")
    @GetMapping("/proposals")
    public ResponseEntity<String> proposals(@AuthenticationPrincipal Jwt jwt) {
        return relay(gateway.gateway(HttpMethod.GET, "/proposals", null, jwt.getTokenValue()));
    }

    @Operation(summary = "Approve a proposal", description = "Role: OFFICER. Forwards the approval to Node-6.")
    @PostMapping("/proposals/{id}/approve")
    public ResponseEntity<String> approve(@PathVariable String id, @AuthenticationPrincipal Jwt jwt) {
        if (!SAFE_ID.matcher(id).matches()) {
            return badRequest("invalid proposal id");
        }
        return relay(gateway.gateway(HttpMethod.POST, "/proposals/" + id + "/approve", null, jwt.getTokenValue()));
    }

    /** Any trader's wallet, for investigating an alert. */
    @Operation(summary = "Inspect a wallet", description = "Role: OFFICER. Any trader's balances and holdings.")
    @GetMapping("/accounts/{userId}")
    public ResponseEntity<String> account(@PathVariable String userId, @AuthenticationPrincipal Jwt jwt) {
        if (!SAFE_ID.matcher(userId).matches()) {
            return badRequest("invalid userId");
        }
        return relay(gateway.gateway(HttpMethod.GET, "/api/accounts/me?userId=" + userId, null, jwt.getTokenValue()));
    }

    @Operation(summary = "Run an AI audit now", description = "Role: OFFICER. Forwards to the agent (Node-8).")
    @PostMapping("/audit")
    public ResponseEntity<String> triggerAudit(@AuthenticationPrincipal Jwt jwt) {
        return relay(gateway.agent(HttpMethod.POST, "/api/agent/audit", jwt.getTokenValue()));
    }

    @Operation(summary = "Last AI audit", description = "Role: OFFICER. The agent's last report, or null before the first audit.")
    @GetMapping("/agent")
    public ResponseEntity<String> agentStatus(@AuthenticationPrincipal Jwt jwt) {
        GatewayClient.Response res = gateway.agent(HttpMethod.GET, "/api/agent/status", jwt.getTokenValue());
        // 204 = no audit yet
        return res.status() == 204 ? ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body("null") : relay(res);
    }

    /** The officer lifts an approved sanction: files the reversal and approves it in one step. */
    @Operation(summary = "Lift a sanction",
            description = "Role: OFFICER. Files the reversal (UNFREEZE_ACCOUNT, UNTHROTTLE_TRADER or RESUME_TICKER) "
                    + "and approves it in one step; the original sanction becomes LIFTED.")
    @PostMapping("/sanctions/lift")
    public ResponseEntity<String> lift(@RequestParam String targetId, @RequestParam String actionType,
                                       @AuthenticationPrincipal Jwt jwt) throws JsonProcessingException {
        String reversal = REVERSAL.get(actionType);
        if (reversal == null || !SAFE_ID.matcher(targetId).matches()) {
            return badRequest("invalid sanction");
        }
        GatewayClient.Response filed = gateway.gateway(HttpMethod.POST, "/proposals", Map.of(
                "targetId", targetId,
                "actionType", reversal,
                "reason", "Lifted by " + jwt.getSubject() + " from the compliance console"), jwt.getTokenValue());
        if (!filed.ok()) return relay(filed);
        String proposalId = objectMapper.readTree(filed.body()).path("proposalId").asText();
        return relay(gateway.gateway(HttpMethod.POST, "/proposals/" + proposalId + "/approve", null, jwt.getTokenValue()));
    }

    private static ResponseEntity<String> badRequest(String message) {
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"" + message + "\"}");
    }

    private static ResponseEntity<String> relay(GatewayClient.Response res) {
        return ResponseEntity.status(res.status()).contentType(MediaType.APPLICATION_JSON).body(res.body());
    }
}
