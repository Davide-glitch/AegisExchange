package com.aegis.marketdata;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Market data", description = "Public quotes built from the event stream")
@RestController
@RequestMapping("/api/market/quotes")
@RequiredArgsConstructor
public class MarketDataController {

    private final MarketDataReplicaService replicaService;

    @Operation(summary = "Live quotes",
            description = "Public. Per stock: last price, best bid and ask, spread, volume and resting orders. Built "
                    + "only from the order-accepted and execution-events topics (read replica, H2).")
    @GetMapping
    public List<QuoteEntity> getQuotes() {
        return replicaService.getAllQuotes();
    }
}
