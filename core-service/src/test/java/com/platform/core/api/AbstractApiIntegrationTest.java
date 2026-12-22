package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.core.AbstractIntegrationTest;
import com.platform.core.UserFixture;
import com.platform.core.domain.Money;
import com.platform.core.TestJwtIssuer;
import com.platform.core.security.JwtProperties;
import com.platform.core.service.DepositResult;
import com.platform.core.service.DepositService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public abstract class AbstractApiIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    protected TestRestTemplate rest;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected DepositService depositService;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected JwtProperties jwtProperties;

    @Autowired
    protected java.time.Clock clock;

    /** Kept for call-site compatibility: wallets are now owned by users, so the value only labels the test. */
    protected static String uniqueCustomer() {
        return "cust-" + UUID.randomUUID();
    }

    /** Creates a user and an empty wallet directly in the database (registration has its own tests). */
    protected UUID createWalletId(String ignoredLabel) {
        return UserFixture.insertCustomerWallet(jdbc, "0", "Asia/Jerusalem");
    }

    protected UUID createWalletId(String ignoredLabel, String timeZone) {
        return UserFixture.insertCustomerWallet(jdbc, "0", timeZone);
    }

    /**
     * Funds a wallet through the internal deposit path. The public deposit endpoint no longer exists, so this returns
     * the same shape the old endpoint did ({@code transactionId}, {@code status}) to keep legacy assertions readable.
     */
    protected ResponseEntity<JsonNode> deposit(UUID walletId, String amount, String idempotencyKey) {
        DepositResult result = depositService.deposit(walletId, Money.ils(new BigDecimal(amount)), idempotencyKey);
        var body = objectMapper.createObjectNode()
                .put("transactionId", result.transaction().transactionId().toString())
                .put("status", result.transaction().status().name());
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(body);
    }

    /** Funds a wallet while a request correlation id is active, as if the old HTTP endpoint had received X-TID. */
    protected ResponseEntity<JsonNode> depositWithTid(UUID walletId, String tid) {
        com.platform.observability.LogContext.init(tid, "sid-" + tid);
        try {
            return deposit(walletId, "10", UUID.randomUUID().toString());
        } finally {
            com.platform.observability.LogContext.clear();
        }
    }

    protected ResponseEntity<JsonNode> post(String path, String json, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(json, headers), JsonNode.class);
    }

    protected ResponseEntity<JsonNode> get(String path) {
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), JsonNode.class);
    }

    protected String tokenFor(UUID userId) {
        return new TestJwtIssuer(jwtProperties, clock).issue(userId);
    }

    /** Token of the user owning the wallet; a valid token of an unknown user when the wallet does not exist. */
    protected String tokenOfWallet(UUID walletId) {
        List<UUID> owners = jdbc.queryForList("SELECT user_id FROM wallet.wallets WHERE wallet_id = ?", UUID.class, walletId);
        return tokenFor(owners.isEmpty() || owners.get(0) == null ? UUID.randomUUID() : owners.get(0));
    }

    protected HttpHeaders bearer(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        return headers;
    }

    protected ResponseEntity<JsonNode> getAs(String token, String path, Object... uriVariables) {
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(bearer(token)), JsonNode.class, uriVariables);
    }

    /** Reads a transaction as the owner of its target wallet (a party to every transaction); a stranger when unknown. */
    protected ResponseEntity<JsonNode> getTransaction(String id) {
        String token;
        try {
            List<UUID> targets = jdbc.queryForList(
                    "SELECT target_wallet_id FROM wallet.transactions WHERE transaction_id = ?", UUID.class, UUID.fromString(id));
            token = targets.isEmpty() ? tokenFor(UUID.randomUUID()) : tokenOfWallet(targets.get(0));
        } catch (IllegalArgumentException malformed) {
            token = tokenFor(UUID.randomUUID());
        }
        return getAs(token, "/api/v1/transactions/" + id);
    }

    protected ResponseEntity<JsonNode> postAs(String token, String path, String json, String idempotencyKey) {
        HttpHeaders headers = bearer(token);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(json, headers), JsonNode.class);
    }

    protected BigDecimal balanceOf(UUID walletId) {
        return jdbc.queryForObject("SELECT balance FROM wallet.wallets WHERE wallet_id = ?", BigDecimal.class, walletId);
    }

    protected BigDecimal ledgerSumOf(UUID walletId) {
        return jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM wallet.ledger_entries WHERE wallet_id = ?", BigDecimal.class, walletId);
    }
}
