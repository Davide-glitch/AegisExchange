package com.aegis.marketdata;

import com.aegis.events.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MarketDataReplicaService {

    private final QuoteRepository quoteRepo;
    private final RestingOrderRepository orderRepo;
    private final ObjectMapper objectMapper;

    /** One listener (one thread) for both topics: no concurrent updates to the same rows. */
    @KafkaListener(topics = {Topics.ORDER_ACCEPTED, Topics.EXECUTION_EVENTS})
    @Transactional
    public void onEvent(MessageEnvelope<?> rawEnvelope, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic) {
        if (Topics.ORDER_ACCEPTED.equals(topic)) {
            onOrderAccepted(objectMapper.convertValue(rawEnvelope.getBody(), OrderPayload.class));
        } else {
            onExecution(objectMapper.convertValue(rawEnvelope.getBody(), ExecutionPayload.class));
        }
    }

    private void onOrderAccepted(OrderPayload order) {
        if (!order.isNew()) return; // cancellations arrive as OrderCancelled executions
        RestingOrderEntity row = orderRepo.findById(order.orderId())
                .orElse(new RestingOrderEntity(order.orderId(), order.ticker(), null, null, 0, false));
        if (row.getSide() != null) return; // duplicate delivery, already applied
        row.setSide(order.side().toUpperCase());
        row.setPrice(order.price());
        row.setRemainingQty(row.getRemainingQty() + order.quantity());
        saveOrDelete(row);
        refreshQuote(order.ticker(), null, 0);
    }

    private void onExecution(ExecutionPayload exec) {
        if (exec.isTrade()) {
            applyFill(exec.buyOrderId(), exec.ticker(), exec.quantity());
            applyFill(exec.sellOrderId(), exec.ticker(), exec.quantity());
            refreshQuote(exec.ticker(), exec.price(), exec.quantity());
        } else if (exec.isCancel()) {
            RestingOrderEntity row = orderRepo.findById(exec.cancelledOrderId())
                    .orElse(new RestingOrderEntity(exec.cancelledOrderId(), exec.ticker(), null, null, 0, false));
            row.setCancelled(true);
            saveOrDelete(row);
            refreshQuote(exec.ticker(), null, 0);
        }
    }

    private void applyFill(String orderId, String ticker, int qty) {
        if (orderId == null) return;
        RestingOrderEntity row = orderRepo.findById(orderId)
                .orElse(new RestingOrderEntity(orderId, ticker, null, null, 0, false));
        row.setRemainingQty(row.getRemainingQty() - qty);
        saveOrDelete(row);
    }

    /** Deletes the row once the order is known and gone; keeps it while events are still missing. */
    private void saveOrDelete(RestingOrderEntity row) {
        boolean orderKnown = row.getSide() != null;
        if (orderKnown && (row.isCancelled() || row.getRemainingQty() <= 0)) {
            orderRepo.delete(row);
        } else {
            orderRepo.save(row);
        }
    }

    private void refreshQuote(String ticker, BigDecimal tradePrice, int tradeQty) {
        QuoteEntity q = quoteRepo.findById(ticker).orElse(new QuoteEntity(ticker, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0L, 0, Instant.now()));
        if (tradePrice != null) {
            q.setLastPrice(tradePrice);
            q.setCumulativeVolume(q.getCumulativeVolume() + tradeQty);
        }
        BigDecimal bid = orderRepo.findTopByTickerAndSideAndRemainingQtyGreaterThanAndCancelledFalseOrderByPriceDesc(ticker, "BUY", 0)
                .map(RestingOrderEntity::getPrice).orElse(BigDecimal.ZERO);
        BigDecimal ask = orderRepo.findTopByTickerAndSideAndRemainingQtyGreaterThanAndCancelledFalseOrderByPriceAsc(ticker, "SELL", 0)
                .map(RestingOrderEntity::getPrice).orElse(BigDecimal.ZERO);
        q.setBestBid(bid);
        q.setBestAsk(ask);
        q.setSpread(bid.signum() > 0 && ask.signum() > 0 ? ask.subtract(bid) : BigDecimal.ZERO);
        q.setActiveOrdersCount((int) orderRepo.countByTickerAndRemainingQtyGreaterThanAndCancelledFalse(ticker, 0));
        q.setUpdatedAt(Instant.now());
        quoteRepo.save(q);
    }

    public List<QuoteEntity> getAllQuotes() {
        return quoteRepo.findAll();
    }
}
