package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public abstract class AbstractTransferIntegrationTest extends AbstractApiIntegrationTest {

    /** Transfers from the owner of {@code source} to the owner of {@code target}, addressed by phone number. */
    protected ResponseEntity<JsonNode> transfer(UUID source, UUID target, String amount, String idempotencyKey) {
        return transferToPhone(tokenOfWallet(source), phoneOfWallet(target), amount, idempotencyKey);
    }

    protected ResponseEntity<JsonNode> transferToPhone(String token, String phone, String amount, String idempotencyKey) {
        String body = "{\"recipientPhoneNumber\":\"" + phone + "\",\"amount\":" + amount + "}";
        return postAs(token, "/api/v1/transfers", body, idempotencyKey);
    }

    /** Phone number of the wallet owner, or a well-formed unregistered number when the wallet has no owner. */
    protected String phoneOfWallet(UUID walletId) {
        List<String> phones = jdbc.queryForList("SELECT u.phone_number FROM wallet.user_directory u JOIN wallet.wallets w ON w.user_id = u.user_id "
                + "WHERE w.wallet_id = ?", String.class, walletId);
        return phones.isEmpty() ? "+972590000000" : phones.get(0);
    }

    protected UUID fundedWallet(String amount) {
        UUID wallet = createWalletId(uniqueCustomer());
        if (new BigDecimal(amount).signum() > 0) {
            deposit(wallet, amount, UUID.randomUUID().toString());
        }
        return wallet;
    }

    protected UUID fundedWallet(String amount, String timeZone) {
        UUID wallet = createWalletId(uniqueCustomer(), timeZone);
        if (new BigDecimal(amount).signum() > 0) {
            deposit(wallet, amount, UUID.randomUUID().toString());
        }
        return wallet;
    }

    protected int transactionCountInitiatedBy(UUID wallet) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM wallet.transactions WHERE initiator_wallet_id = ?", Integer.class, wallet);
    }

    protected interface Call {
        ResponseEntity<JsonNode> run(int index);
    }

    protected List<ResponseEntity<JsonNode>> runConcurrently(int threads, Call call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int index = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return call.run(index);
            }));
        }
        ready.await();
        go.countDown();
        List<ResponseEntity<JsonNode>> results = new ArrayList<>();
        for (Future<ResponseEntity<JsonNode>> future : futures) {
            // A deadlock would hang here: fail the test instead of hanging the build.
            results.add(future.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        return results;
    }

    protected static long count(List<ResponseEntity<JsonNode>> responses, int status) {
        return responses.stream().filter(r -> r.getStatusCode().value() == status).count();
    }

    protected static long countWithErrorCode(List<ResponseEntity<JsonNode>> responses, String errorCode) {
        return responses.stream().filter(r -> errorCode.equals(r.getBody().path("errorCode").asText())).count();
    }
}
