package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.AbstractIntegrationTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.UUID;

public abstract class AbstractApiIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    protected TestRestTemplate rest;

    @Autowired
    protected JdbcTemplate jdbc;

    protected static String uniqueCustomer() {
        return "cust-" + UUID.randomUUID();
    }

    protected ResponseEntity<JsonNode> createWallet(String customerId) {
        return post("/api/v1/wallets", "{\"customerId\":\"" + customerId + "\"}", null);
    }

    protected ResponseEntity<JsonNode> createWallet(String customerId, String timeZone) {
        return post("/api/v1/wallets",
                "{\"customerId\":\"" + customerId + "\",\"timeZone\":\"" + timeZone + "\"}", null);
    }

    protected UUID createWalletId(String customerId, String timeZone) {
        return UUID.fromString(createWallet(customerId, timeZone).getBody().path("walletId").asText());
    }

    protected UUID createWalletId(String customerId) {
        return UUID.fromString(createWallet(customerId).getBody().path("walletId").asText());
    }

    protected ResponseEntity<JsonNode> deposit(UUID walletId, String amount, String idempotencyKey) {
        return post("/api/v1/wallets/" + walletId + "/deposits", "{\"amount\":" + amount + "}", idempotencyKey);
    }

    protected ResponseEntity<JsonNode> post(String path, String json, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(json, headers), JsonNode.class);
    }

    protected BigDecimal balanceOf(UUID walletId) {
        return jdbc.queryForObject("SELECT balance FROM wallets WHERE wallet_id = ?", BigDecimal.class, walletId);
    }

    protected BigDecimal ledgerSumOf(UUID walletId) {
        return jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM ledger_entries WHERE wallet_id = ?", BigDecimal.class, walletId);
    }
}
