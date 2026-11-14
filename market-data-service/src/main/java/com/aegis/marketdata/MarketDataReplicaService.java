package com.aegis.marketdata;

import com.aegis.events.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MarketDataReplicaService {

    private final QuoteRepository quoteRepo;
    private final ObjectMapper objectMapper;

    @KafkaListener(topics = Topics.ORDER_ACCEPTED)
    @Transactional
    public void onOrderAccepted(MessageEnvelope<?> rawEnvelope) {
        OrderPayload order = objectMapper.convertValue(rawEnvelope.getBody(), OrderPayload.class);
        if (!"NEW".equalsIgnoreCase(order.orderType())) return;

        QuoteEntity quote = quoteRepo.findById(order.ticker())
                .orElse(new QuoteEntity(order.ticker(), order.price(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0L, 0, Instant.now()));

        if ("BUY".equalsIgnoreCase(order.side())) {
            if (quote.getBestBid().compareTo(BigDecimal.ZERO) == 0 || order.price().compareTo(quote.getBestBid()) > 0) {
                quote.setBestBid(order.price());
            }
        } else {
            if (quote.getBestAsk().compareTo(BigDecimal.ZERO) == 0 || order.price().compareTo(quote.getBestAsk()) < 0) {
                quote.setBestAsk(order.price());
            }
        }
        updateSpread(quote);
        quote.setActiveOrdersCount(quote.getActiveOrdersCount() + 1);
        quote.setUpdatedAt(Instant.now());
        quoteRepo.save(quote);
    }

    @KafkaListener(topics = Topics.EXECUTION_EVENTS)
    @Transactional
    public void onExecutionEvent(MessageEnvelope<?> rawEnvelope) {
        ExecutionPayload exec = objectMapper.convertValue(rawEnvelope.getBody(), ExecutionPayload.class);
        QuoteEntity quote = quoteRepo.findById(exec.ticker())
                .orElse(new QuoteEntity(exec.ticker(), exec.price(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0L, 0, Instant.now()));

        if ("TradeExecuted".equals(exec.executionType())) {
            quote.setLastPrice(exec.price());
            quote.setCumulativeVolume(quote.getCumulativeVolume() + exec.quantity());
            quote.setActiveOrdersCount(Math.max(0, quote.getActiveOrdersCount() - 1));
        } else if ("OrderCancelled".equals(exec.executionType())) {
            quote.setActiveOrdersCount(Math.max(0, quote.getActiveOrdersCount() - 1));
        }
        quote.setUpdatedAt(Instant.now());
        quoteRepo.save(quote);
    }

    private void updateSpread(QuoteEntity quote) {
        if (quote.getBestBid().compareTo(BigDecimal.ZERO) > 0 && quote.getBestAsk().compareTo(BigDecimal.ZERO) > 0) {
            quote.setSpread(quote.getBestAsk().subtract(quote.getBestBid()).abs());
        }
    }

    public List<QuoteEntity> getAllQuotes() {
        return quoteRepo.findAll();
    }
}
