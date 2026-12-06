package com.aegis.wallet.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.aegis.security.AegisRoles;
import com.aegis.security.AegisSecurity;
import com.aegis.wallet.entity.TraderAccount;
import com.aegis.wallet.repo.ShareHoldingRepository;
import com.aegis.wallet.repo.TraderAccountRepository;
import com.aegis.wallet.repo.WalletOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Wallet API. Traders only ever see and fund their own account (the userId comes from the access
 * token); compliance officers may look at any account.
 */
@Tag(name = "Wallet", description = "Cash, shares and order history in the PostgreSQL ledger (single source of truth)")
@RestController
@RequestMapping("/api/accounts")
@RequiredArgsConstructor
public class AccountController {

    private final TraderAccountRepository accountRepo;
    private final ShareHoldingRepository holdingRepo;
    private final WalletOrderRepository orderRepo;

    /** Officer only: opens an account without a login (registration is POST /api/auth/register). */
    @Operation(summary = "Open a ledger account without a login",
            description = "Role: OFFICER. Creates an account with initialCash (no credentials; self-registration is "
                    + "POST /api/auth/register). An existing account is returned unchanged.")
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

    /** The caller's balances and holdings; an officer passes ?userId= to inspect any account. */
    @Operation(summary = "Balances and share holdings",
            description = "Role: TRADER for your own account (userId optional, must be yours), or OFFICER for any "
                    + "account with ?userId=. Available and reserved cash and shares.")
    @GetMapping("/me")
    public ResponseEntity<?> getMyAccount(@RequestParam(required = false) String userId, Authentication auth) {
        ResponseEntity<?> denied = checkAccess(userId, auth);
        if (denied != null) return denied;
        String target = targetOf(userId, auth);
        return accountRepo.findById(target)
                .<ResponseEntity<?>>map(account -> ResponseEntity.ok(Map.of(
                        "account", account,
                        "holdings", holdingRepo.findByUserId(target))))
                .orElseGet(() -> ResponseEntity.status(404).body(Map.of("error", "Unknown account: " + target)));
    }

    /** The caller's 50 most recent orders (OPEN, FILLED, CANCELLED or REJECTED), newest first. */
    @Operation(summary = "Order history",
            description = "Role: TRADER (own) or OFFICER (?userId=). The 50 most recent orders, newest first: OPEN, "
                    + "FILLED, CANCELLED, or REJECTED with the wallet's reason (e.g. insufficient cash).")
    @GetMapping("/me/orders")
    public ResponseEntity<?> getMyOrders(@RequestParam(required = false) String userId, Authentication auth) {
        ResponseEntity<?> denied = checkAccess(userId, auth);
        if (denied != null) return denied;
        return ResponseEntity.ok(orderRepo.findTop50ByUserIdOrderByCreatedAtDesc(targetOf(userId, auth)));
    }

    /** Adds cash under a row lock, so it can't race with reservations or settlements. */
    @Operation(summary = "Add cash",
            description = "Role: TRADER for your own account, or OFFICER. 0 < amount <= 1,000,000. Takes a row lock "
                    + "(SELECT ... FOR UPDATE), so it never races a reservation or a settlement.")
    @PostMapping("/{userId}/deposit")
    @Transactional
    public ResponseEntity<?> deposit(@PathVariable String userId, @RequestParam BigDecimal amount, Authentication auth) {
        ResponseEntity<?> denied = checkAccess(userId, auth);
        if (denied != null) return denied;
        if (amount == null || amount.signum() <= 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "amount must be positive"));
        }
        if (amount.compareTo(new BigDecimal("1000000")) > 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "at most 1,000,000 per deposit"));
        }
        return accountRepo.findLockedByUserId(userId)
                .<ResponseEntity<?>>map(account -> {
                    account.setAvailableCash(account.getAvailableCash().add(amount));
                    return ResponseEntity.ok(accountRepo.save(account));
                })
                .orElseGet(() -> ResponseEntity.status(404).body(Map.of("error", "Unknown account: " + userId)));
    }

    /** A trader may only name its own account; an officer may name any. Returns null when allowed. */
    private static ResponseEntity<?> checkAccess(String userId, Authentication auth) {
        if (AegisSecurity.hasRole(auth, AegisRoles.OFFICER)) {
            return userId == null || userId.isBlank()
                    ? ResponseEntity.badRequest().body(Map.of("error", "officers must pass ?userId="))
                    : null;
        }
        if (userId != null && !userId.isBlank() && !userId.equals(auth.getName())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Forbidden: " + auth.getName() + " may not access the account of " + userId));
        }
        return null;
    }

    private static String targetOf(String userId, Authentication auth) {
        return AegisSecurity.hasRole(auth, AegisRoles.OFFICER) ? userId : auth.getName();
    }
}
