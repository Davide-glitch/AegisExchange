package com.aegis.wallet.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Entity
@Table(name = "trader_accounts")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TraderAccount {
    @Id
    private String userId;
    private BigDecimal availableCash;
    private BigDecimal reservedCash;

    public BigDecimal totalBalance() {
        BigDecimal avail = (availableCash != null) ? availableCash : BigDecimal.ZERO;
        BigDecimal res = (reservedCash != null) ? reservedCash : BigDecimal.ZERO;
        return avail.add(res);
    }

    public boolean hasAvailableCash(BigDecimal amount) {
        return availableCash != null && amount != null && availableCash.compareTo(amount) >= 0;
    }
}
