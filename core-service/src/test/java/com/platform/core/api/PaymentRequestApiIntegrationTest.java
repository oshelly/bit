package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Payment requests through the real HTTP stack and PostgreSQL (runs at final verification, needs Docker). */
class PaymentRequestApiIntegrationTest extends AbstractTransferIntegrationTest {

    private ResponseEntity<JsonNode> request(UUID requesterWallet, UUID payerWallet, String amount, String key) {
        String body = "{\"payerPhoneNumber\":\"" + phoneOfWallet(payerWallet) + "\",\"amount\":" + amount
                + ",\"note\":\"dinner\"}";
        return postAs(tokenOfWallet(requesterWallet), "/api/v1/payment-requests", body, key);
    }

    private ResponseEntity<JsonNode> accept(UUID payerWallet, String requestId, String key) {
        return postAs(tokenOfWallet(payerWallet), "/api/v1/payment-requests/" + requestId + "/accept", "{}", key);
    }

    private ResponseEntity<JsonNode> reject(UUID payerWallet, String requestId) {
        return postAs(tokenOfWallet(payerWallet), "/api/v1/payment-requests/" + requestId + "/reject", "{}", null);
    }

    @Test
    void createReplayAndPayloadMismatch() {
        UUID requester = fundedWallet("0");
        UUID payer = fundedWallet("100");
        String key = UUID.randomUUID().toString();

        ResponseEntity<JsonNode> created = request(requester, payer, "40", key);
        ResponseEntity<JsonNode> replay = request(requester, payer, "40", key);
        ResponseEntity<JsonNode> mismatch = request(requester, payer, "41", key);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().path("status").asText()).isEqualTo("PENDING");
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getBody().path("requestId").asText()).isEqualTo(created.getBody().path("requestId").asText());
        assertThat(mismatch.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(balanceOf(payer)).isEqualByComparingTo("100");
    }

    @Test
    void selfRequestIs422AndUnknownPayerIs404() {
        UUID requester = fundedWallet("0");
        String self = "{\"payerPhoneNumber\":\"" + phoneOfWallet(requester) + "\",\"amount\":5}";
        String unknown = "{\"payerPhoneNumber\":\"+972590000000\",\"amount\":5}";

        assertThat(postAs(tokenOfWallet(requester), "/api/v1/payment-requests", self, "k-self").getStatusCode().value())
                .isEqualTo(422);
        ResponseEntity<JsonNode> missing = postAs(tokenOfWallet(requester), "/api/v1/payment-requests", unknown, "k-404");
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody().path("detail").asText()).contains("+972590000000");
    }

    @Test
    void acceptMovesMoneyOnceLinksTheTransactionAndReplays() {
        UUID requester = fundedWallet("0");
        UUID payer = fundedWallet("100");
        String id = request(requester, payer, "40", UUID.randomUUID().toString()).getBody().path("requestId").asText();

        ResponseEntity<JsonNode> accepted = accept(payer, id, "a-1");
        ResponseEntity<JsonNode> again = accept(payer, id, "a-2");

        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(accepted.getBody().path("status").asText()).isEqualTo("ACCEPTED");
        String txId = accepted.getBody().path("transactionId").asText();
        assertThat(again.getBody().path("transactionId").asText()).isEqualTo(txId);
        assertThat(balanceOf(payer)).isEqualByComparingTo("60");
        assertThat(balanceOf(requester)).isEqualByComparingTo("40");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.ledger_entries WHERE transaction_id = ?::uuid", Integer.class,
                txId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND transaction_id = ?::uuid", Integer.class,
                txId)).isEqualTo(1);
    }

    @Test
    void onlyThePayerCanAcceptOrReject() {
        UUID requester = fundedWallet("0");
        UUID payer = fundedWallet("100");
        String id = request(requester, payer, "10", UUID.randomUUID().toString()).getBody().path("requestId").asText();

        assertThat(accept(requester, id, "a-1").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(reject(requester, id).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(balanceOf(payer)).isEqualByComparingTo("100");
    }

    @Test
    void rejectIsIdempotentAndAnAcceptedOrRejectedRequestCannotChangeSides() {
        UUID requester = fundedWallet("0");
        UUID payer = fundedWallet("100");
        String rejected = request(requester, payer, "10", UUID.randomUUID().toString()).getBody().path("requestId").asText();
        String accepted = request(requester, payer, "10", UUID.randomUUID().toString()).getBody().path("requestId").asText();

        assertThat(reject(payer, rejected).getBody().path("status").asText()).isEqualTo("REJECTED");
        assertThat(reject(payer, rejected).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(accept(payer, rejected, "a-1").getStatusCode().value()).isEqualTo(422);
        assertThat(accept(payer, accepted, "a-2").getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<JsonNode> late = reject(payer, accepted);
        assertThat(late.getStatusCode().value()).isEqualTo(422);
        assertThat(late.getBody().path("errorCode").asText()).isEqualTo("INVALID_STATE_TRANSITION");
    }

    @Test
    void concurrentAcceptsMoveMoneyExactlyOnce() throws Exception {
        UUID requester = fundedWallet("0");
        UUID payer = fundedWallet("100");
        String id = request(requester, payer, "30", UUID.randomUUID().toString()).getBody().path("requestId").asText();

        List<ResponseEntity<JsonNode>> results = runConcurrently(8, i -> accept(payer, id, "a-" + i));

        assertThat(results).allMatch(r -> r.getStatusCode() == HttpStatus.OK);
        assertThat(balanceOf(payer)).isEqualByComparingTo("70");
        assertThat(balanceOf(requester)).isEqualByComparingTo("30");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.transactions WHERE idempotency_key = ?", Integer.class,
                "payment-request:" + id)).isEqualTo(1);
    }

    @Test
    void insufficientFundsLeavesTheRequestPending() {
        UUID requester = fundedWallet("0");
        UUID payer = fundedWallet("5");
        String id = request(requester, payer, "50", UUID.randomUUID().toString()).getBody().path("requestId").asText();

        assertThat(accept(payer, id, "a-1").getStatusCode().value()).isEqualTo(422);
        assertThat(jdbc.queryForObject("SELECT status FROM wallet.payment_requests WHERE request_id = ?::uuid", String.class, id))
                .isEqualTo("PENDING");
    }

    @Test
    void listIsScopedToTheCallerAndFiltersByRoleAndStatus() {
        UUID requester = fundedWallet("0");
        UUID payer = fundedWallet("100");
        UUID stranger = fundedWallet("0");
        request(requester, payer, "10", UUID.randomUUID().toString());
        request(requester, payer, "20", UUID.randomUUID().toString());

        JsonNode incoming = getAs(tokenOfWallet(payer), "/api/v1/payment-requests?role=INCOMING&status=PENDING&size=1").getBody();
        JsonNode outgoingOfPayer = getAs(tokenOfWallet(payer), "/api/v1/payment-requests?role=OUTGOING").getBody();
        JsonNode strangerView = getAs(tokenOfWallet(stranger), "/api/v1/payment-requests").getBody();

        assertThat(incoming.path("totalElements").asInt()).isEqualTo(2);
        assertThat(incoming.path("totalPages").asInt()).isEqualTo(2);
        assertThat(incoming.path("items")).hasSize(1);
        assertThat(outgoingOfPayer.path("totalElements").asInt()).isZero();
        assertThat(strangerView.path("totalElements").asInt()).isZero();
    }
}
