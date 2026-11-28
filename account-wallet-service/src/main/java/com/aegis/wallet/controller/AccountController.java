package com.aegis.wallet.controller;

import com.aegis.wallet.entity.ShareHolding;
import com.aegis.wallet.entity.TraderAccount;
import com.aegis.wallet.repo.ShareHoldingRepository;
import com.aegis.wallet.repo.TraderAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/accounts")
@RequiredArgsConstructor
public class AccountController {

    private final TraderAccountRepository accountRepo;
    private final ShareHoldingRepository holdingRepo;

    @PostMapping
    public ResponseEntity<TraderAccount> createOrTopUpAccount(
            @RequestParam String userId,
            @RequestParam(defaultValue = "100000.00") BigDecimal initialCash) {
        // Saving an existing account here would write back a stale copy of its balances,
        // overwriting reservations/settlements the Kafka listeners made in the meantime.
        return accountRepo.findById(userId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.ok(
                        accountRepo.save(new TraderAccount(userId, initialCash, BigDecimal.ZERO))));
    }

    @GetMapping("/me")
    public ResponseEntity<?> getMyAccount(@RequestParam(defaultValue = "trader-1") String userId) {
        return accountRepo.findById(userId)
                .<ResponseEntity<?>>map(account -> ResponseEntity.ok(Map.of(
                        "account", account,
                        "holdings", holdingRepo.findByUserId(userId))))
                .orElseGet(() -> ResponseEntity.status(404).body(Map.of("error", "Unknown account: " + userId)));
    }

    /** Adds cash under a row lock, so it can't race with reservations or settlements. */
    @PostMapping("/{userId}/deposit")
    @Transactional
    public ResponseEntity<?> deposit(@PathVariable String userId, @RequestParam BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "amount must be positive"));
        }
        return accountRepo.findLockedByUserId(userId)
                .<ResponseEntity<?>>map(account -> {
                    account.setAvailableCash(account.getAvailableCash().add(amount));
                    return ResponseEntity.ok(accountRepo.save(account));
                })
                .orElseGet(() -> ResponseEntity.status(404).body(Map.of("error", "Unknown account: " + userId)));
    }
}
