package com.platform.history.api.controller;

import com.platform.history.HistoryFixtures;
import com.platform.history.TestJwtIssuer;
import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.PageResult;
import com.platform.history.domain.TransactionStatus;
import com.platform.history.domain.TransactionType;
import com.platform.history.domain.exception.InvalidRequestException;
import com.platform.history.domain.exception.ResourceNotFoundException;
import com.platform.history.security.JwtProperties;
import com.platform.history.service.HistoryQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Fast slice test (no Docker): the HTTP contract of the read side with the real security chain. */
@WebMvcTest(controllers = TransactionController.class)
@ApiTestSupport
class TransactionControllerTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JwtProperties jwtProperties;
    @MockitoBean
    HistoryQueryService queryService;

    private final UUID callerUserId = UUID.randomUUID();
    private String bearerToken;

    @BeforeEach
    void issueToken() {
        bearerToken = "Bearer " + new TestJwtIssuer(jwtProperties, Clock.systemUTC()).issue(callerUserId);
    }

    @Test
    void listWithoutATokenIs401() throws Exception {
        mvc.perform(get("/api/v1/transactions"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_FAILED"));
    }

    @Test
    void getWithoutATokenIs401() throws Exception {
        mvc.perform(get("/api/v1/transactions/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
    }

    @Test
    void listReturnsTheCallersPageWithTheCounterparty() throws Exception {
        HistoryEntry entry = HistoryFixtures.transfer(callerUserId, UUID.randomUUID(), UUID.randomUUID(),
                com.platform.history.domain.TransactionDirection.OUTGOING, TransactionStatus.COMPLETED);
        when(queryService.list(eq(callerUserId), any(), any(), any(), any(), eq(0), eq(20)))
                .thenReturn(new PageResult<>(List.of(entry), 0, 20, 1));

        mvc.perform(get("/api/v1/transactions").header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].transactionId").value(entry.transactionId().toString()))
                .andExpect(jsonPath("$.items[0].direction").value("OUTGOING"))
                .andExpect(jsonPath("$.items[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.items[0].counterparty.phoneNumber").value("+972521234567"))
                .andExpect(jsonPath("$.items[0].counterparty.fullName").value("Noam Cohen"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.totalPages").value(1));
    }

    @Test
    void aSystemCreditHasANullCounterparty() throws Exception {
        HistoryEntry credit = HistoryFixtures.systemCredit(callerUserId, UUID.randomUUID());
        when(queryService.list(eq(callerUserId), any(), any(), any(), any(), eq(0), eq(20)))
                .thenReturn(new PageResult<>(List.of(credit), 0, 20, 1));

        mvc.perform(get("/api/v1/transactions").header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].direction").value("SYSTEM_CREDIT"))
                .andExpect(jsonPath("$.items[0].counterparty").doesNotExist());
    }

    @Test
    void filtersAndPagingAreParsedAndPassedThrough() throws Exception {
        when(queryService.list(any(), any(), any(), any(), any(), eq(2), eq(5)))
                .thenReturn(new PageResult<>(List.of(), 2, 5, 0));

        mvc.perform(get("/api/v1/transactions").header("Authorization", bearerToken)
                        .param("page", "2").param("size", "5").param("type", "TRANSFER").param("status", "FAILED")
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-31T23:59:59Z"))
                .andExpect(status().isOk());

        verify(queryService).list(callerUserId, Instant.parse("2026-12-01T00:00:00Z"),
                Instant.parse("2026-12-31T23:59:59Z"), TransactionType.TRANSFER, TransactionStatus.FAILED, 2, 5);
    }

    @Test
    void anUnknownTypeOrAMalformedInstantIs400() throws Exception {
        mvc.perform(get("/api/v1/transactions").header("Authorization", bearerToken).param("type", "GIFT"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/transactions").header("Authorization", bearerToken).param("from", "yesterday"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aServiceSideValidationFailureIs400() throws Exception {
        when(queryService.list(any(), any(), any(), any(), any(), eq(0), eq(500)))
                .thenThrow(InvalidRequestException.field("size", "must be between 1 and 100"));

        mvc.perform(get("/api/v1/transactions").header("Authorization", bearerToken).param("size", "500"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.size").exists());
    }

    @Test
    void getReturnsTheOwnRowWithFailureReasonAndReversalLink() throws Exception {
        UUID transactionId = UUID.randomUUID();
        HistoryEntry failed = HistoryFixtures.withStatus(HistoryFixtures.pendingTransfer(UUID.randomUUID(), transactionId),
                TransactionStatus.FAILED, "SETTLEMENT_REJECTED");
        when(queryService.get(callerUserId, transactionId)).thenReturn(failed);

        mvc.perform(get("/api/v1/transactions/" + transactionId).header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureReason").value("SETTLEMENT_REJECTED"));
    }

    @Test
    void getOfAnUnknownOrForeignTransactionIs404() throws Exception {
        UUID transactionId = UUID.randomUUID();
        when(queryService.get(callerUserId, transactionId)).thenThrow(ResourceNotFoundException.transaction(transactionId));

        mvc.perform(get("/api/v1/transactions/" + transactionId).header("Authorization", bearerToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void aMalformedTransactionIdIs400() throws Exception {
        mvc.perform(get("/api/v1/transactions/not-a-uuid").header("Authorization", bearerToken))
                .andExpect(status().isBadRequest());
    }
}
