package com.aegis.client;

import com.aegis.security.ServiceTokenClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The simulator's automated traders. Each bot is an ordinary TRADER account that signs in at
 * Node-2 (through the gateway) with its own password and sends its own token, so the bots get no
 * special powers: a frozen bot is refused exactly like a frozen human trader.
 */
@Component
public class BotFleet {

    public static final List<String> BOTS =
            List.of("trader-1", "trader-2", "spoofer-bot", "wash-bot-a", "wash-bot-b", "flood-bot");

    private final GatewayClient gateway;
    private final Map<String, ServiceTokenClient> sessions = new LinkedHashMap<>();

    public BotFleet(GatewayClient gateway,
                    @Value("${gateway.url:http://localhost:8080}") String gatewayUrl,
                    @Value("${aegis.simulator.bot-password}") String botPassword) {
        this.gateway = gateway;
        for (String bot : BOTS) {
            sessions.put(bot, new ServiceTokenClient(gatewayUrl, bot, botPassword));
        }
    }

    public boolean isBot(String userId) {
        return sessions.containsKey(userId);
    }

    public GatewayClient.Response submitOrder(String bot, String ticker, String side, BigDecimal price, int quantity) {
        return call(bot, HttpMethod.POST, "/api/orders",
                Map.of("ticker", ticker, "side", side, "price", price, "quantity", quantity));
    }

    public GatewayClient.Response cancelOrder(String bot, String orderId, String ticker) {
        return call(bot, HttpMethod.DELETE, "/api/orders/" + orderId + "?ticker=" + ticker, null);
    }

    /** Calls the gateway as the bot; after a 401 (e.g. a new cluster) signs in again and retries once. */
    private GatewayClient.Response call(String bot, HttpMethod method, String path, Object body) {
        ServiceTokenClient session = sessions.get(bot);
        if (session == null) {
            return new GatewayClient.Response(400, gateway.errorJson("Unknown simulator bot: " + bot));
        }
        try {
            GatewayClient.Response res = gateway.gateway(method, path, body, session.token());
            if (res.status() == 401) {
                session.invalidate();
                res = gateway.gateway(method, path, body, session.token());
            }
            return res;
        } catch (IllegalStateException e) {
            return new GatewayClient.Response(502, gateway.errorJson("Bot " + bot + " cannot sign in: " + e.getMessage()));
        }
    }
}
