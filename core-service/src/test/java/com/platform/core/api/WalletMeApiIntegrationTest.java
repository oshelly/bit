package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.UserFixture;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class WalletMeApiIntegrationTest extends AbstractApiIntegrationTest {

    @Test
    void meReturnsTheOwnWalletWithItsCurrentBalanceOnly() {
        UUID wallet = createWalletId(uniqueCustomer());
        deposit(wallet, "12.3400", UUID.randomUUID().toString());

        ResponseEntity<JsonNode> response = getAs(tokenOfWallet(wallet), "/api/v1/wallets/me");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<String> names = new ArrayList<>();
        response.getBody().fieldNames().forEachRemaining(names::add);
        assertThat(names).containsExactlyInAnyOrder("walletId", "currency", "balance");
        assertThat(response.getBody().path("walletId").asText()).isEqualTo(wallet.toString());
        assertThat(response.getBody().path("currency").asText()).isEqualTo("ILS");
        assertThat(response.getBody().path("balance").decimalValue()).isEqualByComparingTo("12.34");
    }

    @Test
    void eachUserSeesOnlyTheirOwnWallet() {
        UUID first = createWalletId(uniqueCustomer());
        UUID second = createWalletId(uniqueCustomer());

        assertThat(getAs(tokenOfWallet(first), "/api/v1/wallets/me").getBody().path("walletId").asText())
                .isEqualTo(first.toString());
        assertThat(getAs(tokenOfWallet(second), "/api/v1/wallets/me").getBody().path("walletId").asText())
                .isEqualTo(second.toString());
    }

    @Test
    void withoutATokenIs401() {
        assertThat(get("/api/v1/wallets/me").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void aUserWhoseWalletIsNotProvisionedYetIs404NamingTheUser() {
        // Registered on identity-service (valid token) and present in the directory, but the saga has not created the wallet.
        UUID pending = UserFixture.insertUser(jdbc);

        ResponseEntity<JsonNode> response = getAs(tokenFor(pending), "/api/v1/wallets/me");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().path("detail").asText()).isEqualTo("Wallet of user " + pending + " was not found.");
    }

    @Test
    void thePublicWalletCreationDepositAndLookupByIdEndpointsAreGone() {
        UUID wallet = createWalletId(uniqueCustomer());
        String token = tokenOfWallet(wallet);

        assertThat(postAs(token, "/api/v1/wallets", "{\"customerId\":\"x\"}", null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(postAs(token, "/api/v1/wallets/" + wallet + "/deposits", "{\"amount\":10}", UUID.randomUUID().toString())
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(getAs(token, "/api/v1/wallets/" + wallet).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(balanceOf(wallet)).isEqualByComparingTo("0");
    }
}
