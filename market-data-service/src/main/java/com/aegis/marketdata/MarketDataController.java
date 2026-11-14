package com.aegis.marketdata;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/market/quotes")
@RequiredArgsConstructor
public class MarketDataController {

    private final MarketDataReplicaService replicaService;

    @GetMapping
    public List<QuoteEntity> getQuotes() {
        return replicaService.getAllQuotes();
    }
}
