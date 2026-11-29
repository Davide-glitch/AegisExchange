package com.aegis.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Watches the cluster for the dashboard: a TCP probe of every node and infrastructure service
 * (in parallel, 400 ms timeout), and the partition ownership each matching node reports.
 *
 * <p>The node list comes from {@code CLUSTER_NODES} ({@code id=host:port,...}); the multi-laptop
 * scripts set it to the laptops' IP addresses.
 */
@Component
public class ClusterMonitor {

    public record NodeStatus(String id, String address, boolean up, long latencyMs) {}

    private static final int CONNECT_TIMEOUT_MS = 400;
    private static final long CACHE_MS = 1500;

    private final Map<String, String> nodes = new LinkedHashMap<>();
    private final GatewayClient gateway;
    private final ObjectMapper objectMapper;

    private List<NodeStatus> cached = List.of();
    private long cachedAt;

    public ClusterMonitor(@Value("${cluster.nodes}") String spec, GatewayClient gateway, ObjectMapper objectMapper) {
        for (String entry : spec.split(",")) {
            String[] kv = entry.trim().split("=", 2);
            if (kv.length == 2 && kv[1].contains(":")) {
                nodes.put(kv[0].trim(), kv[1].trim());
            }
        }
        this.gateway = gateway;
        this.objectMapper = objectMapper;
    }

    public synchronized List<NodeStatus> nodes() {
        long now = System.currentTimeMillis();
        if (now - cachedAt < CACHE_MS) {
            return cached;
        }
        List<NodeStatus> result = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<NodeStatus>> probes = new ArrayList<>();
            nodes.forEach((id, address) -> probes.add(pool.submit(() -> probe(id, address))));
            for (Future<NodeStatus> f : probes) {
                try {
                    result.add(f.get());
                } catch (Exception e) {
                    // a probe never throws; keep the list complete anyway
                }
            }
        }
        cached = List.copyOf(result);
        cachedAt = System.currentTimeMillis();
        return cached;
    }

    /** One entry per matching node: its status answer, or {@code up: false}. */
    public List<Map<String, Object>> matchingStatus(String token) {
        List<Map<String, Object>> result = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Map<String, Object>>> calls = new ArrayList<>();
            nodes.forEach((id, address) -> {
                if (id.startsWith("node-3")) {
                    calls.add(pool.submit(() -> matchingNode(id, address, token)));
                }
            });
            for (Future<Map<String, Object>> f : calls) {
                try {
                    result.add(f.get());
                } catch (Exception e) {
                    // matchingNode never throws
                }
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> matchingNode(String id, String address, String token) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("nodeId", id);
        entry.put("address", address);
        GatewayClient.Response res = gateway.probe("http://" + address + "/api/matching/status", token);
        if (!res.ok()) {
            entry.put("up", false);
            entry.put("status", res.status());
            return entry;
        }
        try {
            entry.putAll(objectMapper.readValue(res.body(), Map.class));
            entry.put("nodeId", id);
            entry.put("up", true);
        } catch (Exception e) {
            entry.put("up", false);
        }
        return entry;
    }

    private static NodeStatus probe(String id, String address) {
        int colon = address.lastIndexOf(':');
        String host = address.substring(0, colon);
        int port;
        try {
            port = Integer.parseInt(address.substring(colon + 1));
        } catch (NumberFormatException e) {
            return new NodeStatus(id, address, false, -1);
        }
        long start = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            return new NodeStatus(id, address, true, Math.max(0, (System.nanoTime() - start) / 1_000_000));
        } catch (IOException | IllegalArgumentException e) {
            return new NodeStatus(id, address, false, -1);
        }
    }
}
