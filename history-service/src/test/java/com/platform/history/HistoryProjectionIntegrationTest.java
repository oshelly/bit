package com.platform.history;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.TransactionDirection;
import com.platform.history.domain.TransactionStatus;
import com.platform.history.domain.port.HistoryStore;
import com.platform.history.security.JwtProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import static com.platform.history.HistoryFixtures.pendingTransfer;
import static com.platform.history.HistoryFixtures.transfer;
import static com.platform.history.HistoryFixtures.withStatus;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Docker test: real PostgreSQL upsert state guard, the Kafka projector end to end, and the HTTP read side. */
class HistoryProjectionIntegrationTest extends AbstractIntegrationTest {

    private static final String TOPIC = "transactions.lifecycle.events";

    @Autowired
    private HistoryStore store;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private KafkaTemplate<String, String> kafka;
    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JwtProperties jwtProperties;

    private String statusOf(UUID ownerWalletId, UUID transactionId) {
        return jdbc.queryForList("SELECT status FROM history.transaction_history_view "
                + "WHERE owner_wallet_id = ? AND transaction_id = ?", String.class, ownerWalletId, transactionId)
                .stream().findFirst().orElse(null);
    }

    private static String payloadOf(HistoryEntry entry) {
        return "{\"ownerUserId\":\"" + entry.ownerUserId() + "\",\"ownerWalletId\":\"" + entry.ownerWalletId()
                + "\",\"transactionId\":\"" + entry.transactionId() + "\",\"occurredAt\":\"" + entry.occurredAt()
                + "\",\"amount\":\"" + entry.amount().toPlainString() + "\",\"currency\":\"ILS\",\"transactionType\":\""
                + entry.transactionType() + "\",\"direction\":\"" + entry.direction() + "\",\"status\":\""
                + entry.status() + "\",\"counterpartyUserId\":\"" + entry.counterpartyUserId()
                + "\",\"counterpartyPhone\":\"" + entry.counterpartyPhone() + "\",\"counterpartyFullName\":\""
                + entry.counterpartyFullName() + "\",\"failureReason\":" + (entry.failureReason() == null ? "null"
                : "\"" + entry.failureReason() + "\"") + ",\"reversesTransactionId\":null}";
    }

    @Test
    void theUpsertAdvancesAPendingRowAndNeverTouchesATerminalOne() {
        UUID walletId = UUID.randomUUID();
        UUID transactionId = UUID.randomUUID();
        HistoryEntry pending = pendingTransfer(walletId, transactionId);

        assertThat(store.upsert(pending)).isTrue();
        assertThat(store.upsert(pending)).as("a replayed PENDING rewrites the same state").isTrue();
        assertThat(store.upsert(withStatus(pending, TransactionStatus.COMPLETED, null))).isTrue();
        assertThat(store.upsert(pending)).as("a late PENDING must not overwrite COMPLETED").isFalse();
        assertThat(store.upsert(withStatus(pending, TransactionStatus.FAILED, "SETTLEMENT_REJECTED"))).isFalse();

        assertThat(statusOf(walletId, transactionId)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM history.transaction_history_view WHERE transaction_id = ?",
                Integer.class, transactionId)).isEqualTo(1);
    }

    @Test
    void theTwoOwnerWalletsOfOneTransferAreSeparateRows() {
        UUID transactionId = UUID.randomUUID();
        HistoryEntry outgoing = pendingTransfer(UUID.randomUUID(), transactionId);
        HistoryEntry incoming = transfer(UUID.randomUUID(), UUID.randomUUID(), transactionId,
                TransactionDirection.INCOMING, TransactionStatus.PENDING);

        store.upsert(outgoing);
        store.upsert(incoming);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM history.transaction_history_view WHERE transaction_id = ?",
                Integer.class, transactionId)).isEqualTo(2);
    }

    @Test
    void aKafkaEventIsProjectedAndAStaleOneIsIgnoredAndReadableOverHttp() {
        UUID walletId = UUID.randomUUID();
        UUID transactionId = UUID.randomUUID();
        HistoryEntry pending = pendingTransfer(walletId, transactionId);
        HistoryEntry completed = withStatus(pending, TransactionStatus.COMPLETED, null);

        kafka.send(TOPIC, walletId.toString(), payloadOf(pending));
        kafka.send(TOPIC, walletId.toString(), payloadOf(completed));
        kafka.send(TOPIC, walletId.toString(), payloadOf(pending));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(statusOf(walletId, transactionId)).isEqualTo("COMPLETED"));
        // The stale PENDING arrived last; give the projector time to consume it, then re-check the guard.
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(statusOf(walletId, transactionId)).isEqualTo("COMPLETED"));

        String token = new TestJwtIssuer(jwtProperties, Clock.systemUTC()).issue(pending.ownerUserId());
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<JsonNode> page = rest.exchange("/api/v1/transactions?type=TRANSFER&status=COMPLETED",
                HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getBody().path("totalElements").asInt()).isEqualTo(1);
        assertThat(page.getBody().path("items").get(0).path("counterparty").path("fullName").asText()).isEqualTo("Noam Cohen");
        ResponseEntity<JsonNode> single = rest.exchange("/api/v1/transactions/" + transactionId, HttpMethod.GET,
                new HttpEntity<>(headers), JsonNode.class);
        assertThat(single.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(single.getBody().path("status").asText()).isEqualTo("COMPLETED");

        HttpHeaders stranger = new HttpHeaders();
        stranger.setBearerAuth(new TestJwtIssuer(jwtProperties, Clock.systemUTC()).issue(UUID.randomUUID()));
        assertThat(rest.exchange("/api/v1/transactions/" + transactionId, HttpMethod.GET, new HttpEntity<>(stranger),
                JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void anUnreadablePayloadIsDeadLetteredWithoutBlockingTheNextEvent() {
        UUID walletId = UUID.randomUUID();
        UUID transactionId = UUID.randomUUID();

        kafka.send(TOPIC, walletId.toString(), "not json");
        kafka.send(TOPIC, walletId.toString(), payloadOf(pendingTransfer(walletId, transactionId)));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(statusOf(walletId, transactionId)).isEqualTo("PENDING"));
    }
}
