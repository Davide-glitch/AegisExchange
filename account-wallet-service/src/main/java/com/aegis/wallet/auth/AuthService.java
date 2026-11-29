package com.aegis.wallet.auth;

import com.aegis.events.TickerPartitioner;
import com.aegis.security.AegisRoles;
import com.aegis.wallet.entity.ShareHolding;
import com.aegis.wallet.entity.TraderAccount;
import com.aegis.wallet.repo.ShareHoldingRepository;
import com.aegis.wallet.repo.TraderAccountRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Credentials of every identity: the demo traders and bots, the compliance officer, and the two
 * machine identities of the SecOps plane (the AI agent and the MCP server). Passwords are BCrypt
 * hashed; five wrong passwords lock a username for 30 seconds.
 */
@Slf4j
@Service
public class AuthService {

    /** Outcome of a sign-in attempt. */
    public sealed interface LoginResult {
        record Success(UserCredential user) implements LoginResult {}
        record BadCredentials() implements LoginResult {}
        record Locked(long retryAfterSeconds) implements LoginResult {}
    }

    /** A registration request the caller must fix (400) or that clashes with an existing name (409). */
    public static class RegistrationException extends RuntimeException {
        private final boolean conflict;

        RegistrationException(String message, boolean conflict) {
            super(message);
            this.conflict = conflict;
        }

        public boolean isConflict() {
            return conflict;
        }
    }

    public static final List<String> DEMO_TRADERS =
            List.of("trader-1", "trader-2", "spoofer-bot", "wash-bot-a", "wash-bot-b", "flood-bot");
    public static final String OFFICER_USERNAME = "officer";
    public static final String AGENT_USERNAME = "secops-agent";
    public static final String MCP_USERNAME = "mcp-server";

    private static final Pattern USERNAME = Pattern.compile("^[a-z0-9][a-z0-9-]{2,31}$");
    private static final Set<String> RESERVED = Set.of(OFFICER_USERNAME, AGENT_USERNAME, MCP_USERNAME,
            "admin", "administrator", "root", "system", "compliance", "node-2");
    private static final int MAX_FAILURES = 5;
    private static final Duration LOCKOUT = Duration.ofSeconds(30);
    private static final BigDecimal NEW_TRADER_CASH = new BigDecimal("100000.00");
    private static final int NEW_TRADER_SHARES = 100;

    private record Failures(int count, Instant lockedUntil) {}

    private final UserCredentialRepository users;
    private final TraderAccountRepository accounts;
    private final ShareHoldingRepository holdings;
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private final Map<String, Failures> failures = new ConcurrentHashMap<>();
    // Compared against when the username does not exist, so unknown and known names take as long
    private final String dummyHash;

    private final String traderPassword;
    private final String officerPassword;
    private final String agentSecret;
    private final String mcpSecret;

    public AuthService(UserCredentialRepository users, TraderAccountRepository accounts, ShareHoldingRepository holdings,
                       @Value("${aegis.auth.trader-password}") String traderPassword,
                       @Value("${aegis.auth.officer-password}") String officerPassword,
                       @Value("${aegis.auth.agent-secret}") String agentSecret,
                       @Value("${aegis.auth.mcp-secret}") String mcpSecret) {
        this.users = users;
        this.accounts = accounts;
        this.holdings = holdings;
        this.traderPassword = traderPassword;
        this.officerPassword = officerPassword;
        this.agentSecret = agentSecret;
        this.mcpSecret = mcpSecret;
        this.dummyHash = passwordEncoder.encode("not-a-real-password");
    }

    /** Creates the demo identities once (the wallet's ledger seeding creates the traders' accounts). */
    @EventListener(ApplicationReadyEvent.class)
    @Order(0)
    public void seedIdentities() {
        for (String trader : DEMO_TRADERS) {
            seed(trader, traderPassword, AegisRoles.TRADER, trader);
        }
        seed(OFFICER_USERNAME, officerPassword, AegisRoles.OFFICER, "Compliance Officer");
        seed(AGENT_USERNAME, agentSecret, AegisRoles.AGENT, "AI SecOps Agent (Node-8)");
        seed(MCP_USERNAME, mcpSecret, AegisRoles.AGENT, "MCP Server (Node-7)");
        log.info("[Node-2 Auth] {} identities ready (traders, officer, secops-agent, mcp-server)", users.count());
    }

    private void seed(String username, String password, String role, String displayName) {
        if (!users.existsById(username)) {
            users.save(new UserCredential(username, passwordEncoder.encode(password), role, displayName, Instant.now()));
        }
    }

    public LoginResult authenticate(String username, String password) {
        String name = username == null ? "" : username.trim().toLowerCase();
        Failures f = failures.get(name);
        if (f != null && f.lockedUntil() != null && Instant.now().isBefore(f.lockedUntil())) {
            return new LoginResult.Locked(Math.max(1, Duration.between(Instant.now(), f.lockedUntil()).toSeconds()));
        }

        Optional<UserCredential> user = name.isEmpty() ? Optional.empty() : users.findById(name);
        String hash = user.map(UserCredential::getPasswordHash).orElse(dummyHash);
        boolean matches = fitsBcrypt(password) && passwordEncoder.matches(password, hash);
        if (user.isPresent() && matches) {
            failures.remove(name);
            return new LoginResult.Success(user.get());
        }

        if (failures.size() > 10_000) {
            failures.clear(); // bound the memory a flood of random usernames can take
        }
        failures.compute(name, (k, old) -> {
            int count = (old == null || old.lockedUntil() != null) ? 1 : old.count() + 1;
            if (count >= MAX_FAILURES) {
                log.warn("[Node-2 Auth] {} failed sign-ins for '{}': locked for {} s", count, k, LOCKOUT.toSeconds());
                return new Failures(count, Instant.now().plus(LOCKOUT));
            }
            return new Failures(count, null);
        });
        return new LoginResult.BadCredentials();
    }

    /**
     * Self-service sign-up of a new TRADER with 100,000 in cash and a starter portfolio of 100
     * shares of each listed stock. Officers and machine identities can't be created this way.
     */
    @Transactional
    public UserCredential registerTrader(String username, String password) {
        String name = username == null ? "" : username.trim().toLowerCase();
        if (!USERNAME.matcher(name).matches()) {
            throw new RegistrationException("Username: 3-32 characters, lowercase letters, digits and '-'", false);
        }
        if (password == null || password.length() < 8 || !fitsBcrypt(password)) {
            throw new RegistrationException("Password: at least 8 characters (at most 72 bytes)", false);
        }
        if (RESERVED.contains(name) || users.existsById(name) || accounts.existsById(name)) {
            throw new RegistrationException("Username '" + name + "' is taken", true);
        }
        UserCredential user = users.save(new UserCredential(name, passwordEncoder.encode(password),
                AegisRoles.TRADER, name, Instant.now()));
        accounts.save(new TraderAccount(name, NEW_TRADER_CASH, BigDecimal.ZERO));
        for (String ticker : TickerPartitioner.LISTED_TICKERS) {
            holdings.save(new ShareHolding(null, name, ticker, NEW_TRADER_SHARES, 0));
        }
        log.info("[Node-2 Auth] Registered new trader {}", name);
        return user;
    }

    /** BCrypt only uses the first 72 bytes of a password, so longer ones are refused (CVE-2025-22228). */
    private static boolean fitsBcrypt(String password) {
        return password != null && password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
}
