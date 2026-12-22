package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The sender is always the caller; a transaction is readable only by transactions they are a party to. */
class OwnershipIntegrationTest extends AbstractTransferIntegrationTest {

    @Test
    void theOwnerCanTransferFromTheirOwnWallet() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");

        assertThat(transfer(source, target, "10", UUID.randomUUID().toString()).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
    }

}
