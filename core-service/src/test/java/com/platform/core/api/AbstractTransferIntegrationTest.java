package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.domain.DailyLimit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public abstract class AbstractTransferIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    protected StringRedisTemplate redis;

    @Autowired
    protected Clock clock;

    protected ResponseEntity<JsonNode> transfer(UUID source, UUID target, String amount, String idempotencyKey) {
        String body = "{\"sourceWalletId\":\"" + source + "\",\"targetWalletId\":\"" + target
                + "\",\"amount\":" + amount + "}";
        return postAs(tokenOfWallet(source), "/api/v1/transfers", body, idempotencyKey);
    }

    protected UUID fundedWallet(String amount) {
        UUID wallet = createWalletId(uniqueCustomer());
        if (new BigDecimal(amount).signum() > 0) {
            deposit(wallet, amount, UUID.randomUUID().toString());
        }
        return wallet;
    }

    protected long usedUnits(UUID wallet) {
        return usedUnits(wallet, DailyLimit.DEFAULT_ZONE);
    }

    protected long usedUnits(UUID wallet, ZoneId zone) {
        String value = redis.opsForValue().get(DailyLimit.keyFor(wallet, zone, clock.instant()));
        return value == null ? 0L : Long.parseLong(value);
    }

    protected UUID fundedWallet(String amount, String timeZone) {
        UUID wallet = createWalletId(uniqueCustomer(), timeZone);
        if (new BigDecimal(amount).signum() > 0) {
            deposit(wallet, amount, UUID.randomUUID().toString());
        }
        return wallet;
    }

    protected int transactionCountInitiatedBy(UUID wallet) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE initiator_wallet_id = ?", Integer.class, wallet);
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
