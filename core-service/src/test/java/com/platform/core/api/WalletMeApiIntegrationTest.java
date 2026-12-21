package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class WalletMeApiIntegrationTest extends AbstractAuthIntegrationTest {

    @Test
    void meReturnsTheOwnWalletWithItsCurrentBalanceOnly() {
        JsonNode user = registeredUser();
        UUID wallet = UUID.fromString(user.path("walletId").asText());
        deposit(wallet, "12.3400", UUID.randomUUID().toString());

        ResponseEntity<JsonNode> response = getAs(user.path("token").asText(), "/api/v1/wallets/me");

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
        JsonNode first = registeredUser();
        JsonNode second = registeredUser();

        assertThat(getAs(first.path("token").asText(), "/api/v1/wallets/me").getBody().path("walletId").asText())
                .isEqualTo(first.path("walletId").asText());
        assertThat(getAs(second.path("token").asText(), "/api/v1/wallets/me").getBody().path("walletId").asText())
                .isEqualTo(second.path("walletId").asText());
    }

    @Test
    void withoutATokenIs401() {
        assertThat(get("/api/v1/wallets/me").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void aUserWithoutAWalletIs404NamingTheUser() {
        UUID orphan = com.platform.core.UserFixture.insertUser(jdbc);

        ResponseEntity<JsonNode> response = getAs(tokenFor(orphan), "/api/v1/wallets/me");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().path("detail").asText()).isEqualTo("Wallet of user " + orphan + " was not found.");
    }

    @Test
    void thePublicWalletCreationDepositAndLookupByIdEndpointsAreGone() {
        JsonNode user = registeredUser();
        String token = user.path("token").asText();
        String wallet = user.path("walletId").asText();

        assertThat(postAs(token, "/api/v1/wallets", "{\"customerId\":\"x\"}", null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(postAs(token, "/api/v1/wallets/" + wallet + "/deposits", "{\"amount\":10}", UUID.randomUUID().toString())
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(getAs(token, "/api/v1/wallets/" + wallet).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(balanceOf(UUID.fromString(wallet))).isEqualByComparingTo("0");
    }
}
