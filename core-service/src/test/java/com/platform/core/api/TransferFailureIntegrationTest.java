package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.domain.EntryType;
import com.platform.core.domain.LedgerEntryDraft;
import com.platform.core.domain.Money;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.exception.ExternalDependencyException;
import com.platform.core.domain.port.DailyLimitStore;
import com.platform.core.domain.port.LedgerStore;
import com.platform.core.repository.LedgerStoreAdapter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class TransferFailureIntegrationTest extends AbstractTransferIntegrationTest {

    @MockitoSpyBean
    private LedgerStore ledgerStore;

    @MockitoSpyBean
    private DailyLimitStore limitStore;

    @Autowired
    private MeterRegistry meterRegistry;

    private double compensationCount(String outcome) {
        Counter counter = meterRegistry.find("payments.limit.compensation.total").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void failureAfterTheLimitCommitRollsBackFundsAndRestoresTheCounter() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        double before = compensationCount("SUCCESS");
        doThrow(new ConflictException()).when(ledgerStore).append(any(), any(), any());

        ResponseEntity<JsonNode> response = transfer(source, target, "40", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
        assertThat(balanceOf(target)).isEqualByComparingTo("0");
        assertThat(usedUnits(source)).isZero();
        assertThat(compensationCount("SUCCESS")).isEqualTo(before + 1);
    }

    @Test
    void databaseRejectionAtCommitTimeAlsoRestoresTheCounter() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        LedgerStoreAdapter realLedger = new LedgerStoreAdapter(jdbc);
        // Tamper with the credit leg so the deferred zero-sum trigger fails during COMMIT.
        doAnswer(invocation -> {
            UUID transactionId = invocation.getArgument(0);
            LedgerEntryDraft entry = invocation.getArgument(1);
            Money balanceAfter = invocation.getArgument(2);
            LedgerEntryDraft written = entry.entryType() == EntryType.CREDIT
                    ? new LedgerEntryDraft(entry.walletId(), EntryType.CREDIT, entry.amount().add(Money.ils("0.0001")))
                    : entry;
            realLedger.append(transactionId, written, balanceAfter);
            return null;
        }).when(ledgerStore).append(any(), any(), any());

        ResponseEntity<JsonNode> response = transfer(source, target, "40", UUID.randomUUID().toString());

        assertThat(response.getStatusCode().is5xxServerError()).isTrue();
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
        assertThat(balanceOf(target)).isEqualByComparingTo("0");
        assertThat(usedUnits(source)).isZero();
    }

    @Test
    void failedLimitCommitIsNotCompensatedBecauseItsOutcomeIsUnknown() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        doThrow(ExternalDependencyException.unavailable()).when(limitStore).commit(any(), any(), any());

        ResponseEntity<JsonNode> response = transfer(source, target, "40", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("EXTERNAL_DEPENDENCY_UNAVAILABLE");
        verify(limitStore, never()).compensate(any());
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
        assertThat(balanceOf(target)).isEqualByComparingTo("0");
    }

    @Test
    void redisUnavailableAtTheIngressGateFailsClosedWithoutSideEffects() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        doThrow(ExternalDependencyException.unavailable()).when(limitStore).checkWithinLimit(any(), any(), any());

        ResponseEntity<JsonNode> response = transfer(source, target, "40", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
        assertThat(transactionCountInitiatedBy(source)).isEqualTo(1);
        verify(limitStore, never()).commit(any(), any(), any());
    }
}
