package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class WalletApiIntegrationTest extends AbstractApiIntegrationTest {

    @Test
    void createsWalletWithZeroBalanceAndSurrogateId() {
        String customer = uniqueCustomer();

        ResponseEntity<JsonNode> response = createWallet(customer);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode body = response.getBody();
        assertThat(UUID.fromString(body.path("walletId").asText())).isNotNull();
        assertThat(body.path("customerId").asText()).isEqualTo(customer);
        assertThat(body.path("currency").asText()).isEqualTo("ILS");
        assertThat(body.path("balance").decimalValue()).isEqualByComparingTo("0");
    }

    @Test
    void timeZoneDefaultsToJerusalemWhenOmitted() {
        String customer = uniqueCustomer();

        ResponseEntity<JsonNode> response = createWallet(customer);

        assertThat(response.getBody().path("timeZone").asText()).isEqualTo("Asia/Jerusalem");
        assertThat(jdbc.queryForObject("SELECT time_zone FROM wallets WHERE customer_id = ?", String.class, customer))
                .isEqualTo("Asia/Jerusalem");
    }

    @Test
    void explicitTimeZoneIsStoredAndReturnedOnCreateAndGet() {
        String customer = uniqueCustomer();

        ResponseEntity<JsonNode> created = createWallet(customer, "America/New_York");
        UUID walletId = UUID.fromString(created.getBody().path("walletId").asText());
        ResponseEntity<JsonNode> fetched = rest.getForEntity("/api/v1/wallets/" + walletId, JsonNode.class);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().path("timeZone").asText()).isEqualTo("America/New_York");
        assertThat(fetched.getBody().path("timeZone").asText()).isEqualTo("America/New_York");
        assertThat(jdbc.queryForObject("SELECT time_zone FROM wallets WHERE wallet_id = ?", String.class, walletId))
                .isEqualTo("America/New_York");
    }

    @Test
    void invalidTimeZoneIsRejectedWithBadRequestNamingTheField() {
        for (String invalid : List.of("Mars/Base", "+02:00", "UTC+2", "not a zone")) {
            String customer = uniqueCustomer();

            ResponseEntity<JsonNode> response = createWallet(customer, invalid);

            assertThat(response.getStatusCode()).as(invalid).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(response.getBody().path("errorCode").asText()).isEqualTo("INVALID_REQUEST");
            assertThat(response.getBody().path("detail").asText()).startsWith("timeZone:");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallets WHERE customer_id = ?", Integer.class, customer))
                    .isZero();
        }
    }

    @Test
    void repeatedCreateKeepsTheOriginalTimeZone() {
        String customer = uniqueCustomer();
        createWallet(customer, "Asia/Tokyo");

        ResponseEntity<JsonNode> second = createWallet(customer, "America/New_York");

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody().path("timeZone").asText()).isEqualTo("Asia/Tokyo");
    }

    @Test
    void secondCreateForSameCustomerReturnsExistingWalletWithOk() {
        String customer = uniqueCustomer();
        JsonNode first = createWallet(customer).getBody();

        ResponseEntity<JsonNode> second = createWallet(customer);

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody().path("walletId").asText()).isEqualTo(first.path("walletId").asText());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallets WHERE customer_id = ?", Integer.class, customer))
                .isEqualTo(1);
    }

    @Test
    void concurrentCreatesProduceExactlyOneWallet() throws Exception {
        String customer = uniqueCustomer();
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return createWallet(customer);
            }));
        }
        ready.await();
        go.countDown();

        Set<String> ids = new HashSet<>();
        int created = 0;
        for (Future<ResponseEntity<JsonNode>> future : futures) {
            ResponseEntity<JsonNode> response = future.get();
            assertThat(response.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.OK);
            if (response.getStatusCode() == HttpStatus.CREATED) {
                created++;
            }
            ids.add(response.getBody().path("walletId").asText());
        }
        pool.shutdown();

        assertThat(created).isEqualTo(1);
        assertThat(ids).hasSize(1);
    }

    @Test
    void getReturnsWalletAndUnknownIdIsNotFound() {
        UUID walletId = createWalletId(uniqueCustomer());

        ResponseEntity<JsonNode> found = rest.getForEntity("/api/v1/wallets/" + walletId, JsonNode.class);
        ResponseEntity<JsonNode> missing = rest.getForEntity("/api/v1/wallets/" + UUID.randomUUID(), JsonNode.class);

        assertThat(found.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(found.getBody().path("walletId").asText()).isEqualTo(walletId.toString());
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody().path("errorCode").asText()).isEqualTo("RESOURCE_NOT_FOUND");
    }

    @Test
    void fundingWalletsAreNotExposedThroughTheApi() {
        ResponseEntity<JsonNode> response = rest.getForEntity(
                "/api/v1/wallets/00000000-0000-0000-0000-000000000000", JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void reservedFundingCustomerPrefixIsRejected() {
        ResponseEntity<JsonNode> response = createWallet("SYSTEM_FUNDING_00");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("BUSINESS_RULE_VIOLATION");
    }

    @Test
    void rejectsBlankCustomerIdAndUnsupportedCurrency() {
        assertThat(post("/api/v1/wallets", "{\"customerId\":\"\"}", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        ResponseEntity<JsonNode> usd = post("/api/v1/wallets",
                "{\"customerId\":\"" + uniqueCustomer() + "\",\"currency\":\"USD\"}", null);
        assertThat(usd.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(usd.getBody().path("errorCode").asText()).isEqualTo("INVALID_REQUEST");
    }
}
