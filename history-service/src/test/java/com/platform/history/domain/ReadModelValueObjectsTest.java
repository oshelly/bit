package com.platform.history.domain;

import com.platform.history.HistoryFixtures;
import com.platform.history.api.dto.TransactionHistoryItemResponse;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Fast unit test of the small value objects of the read side. */
class ReadModelValueObjectsTest {

    private static final Instant NOON = Instant.parse("2026-12-21T12:00:00Z");

    @Test
    void equalBoundsAreAllowedAndASingleBoundIsAllowed() {
        assertThat(TransactionHistoryFilter.of(NOON, NOON, null, null).from()).isEqualTo(NOON);
        assertThat(TransactionHistoryFilter.of(NOON, null, null, null).to()).isNull();
        assertThat(TransactionHistoryFilter.of(null, NOON, TransactionType.DEPOSIT, TransactionStatus.PENDING).type())
                .isEqualTo(TransactionType.DEPOSIT);
        assertThat(TransactionHistoryFilter.none().from()).isNull();
    }

    @Test
    void fromAfterToIsRejected() {
        assertThatThrownBy(() -> TransactionHistoryFilter.of(NOON.plusSeconds(1), NOON, null, null))
                .isInstanceOf(com.platform.history.domain.exception.InvalidRequestException.class);
    }

    @Test
    void totalPagesRoundsUpAndIsZeroForAZeroSize() {
        assertThat(new PageResult<>(List.of(), 0, 20, 41).totalPages()).isEqualTo(3);
        assertThat(new PageResult<>(List.of(), 0, 20, 40).totalPages()).isEqualTo(2);
        assertThat(new PageResult<>(List.of(), 0, 0, 5).totalPages()).isZero();
    }

    @Test
    void aCounterpartyIsPresentWhenOnlyTheUserIdOrOnlyThePhoneIsKnown() {
        HistoryEntry base = HistoryFixtures.pendingTransfer(UUID.randomUUID(), UUID.randomUUID());
        HistoryEntry onlyUserId = new HistoryEntry(base.ownerUserId(), base.ownerWalletId(), base.transactionId(),
                base.occurredAt(), base.amount(), base.currency(), base.transactionType(), base.direction(),
                base.status(), UUID.randomUUID(), null, null, null, null);
        HistoryEntry onlyPhone = new HistoryEntry(base.ownerUserId(), base.ownerWalletId(), base.transactionId(),
                base.occurredAt(), base.amount(), base.currency(), base.transactionType(), base.direction(),
                base.status(), null, "+972521234567", null, null, null);

        assertThat(TransactionHistoryItemResponse.from(onlyUserId).counterparty()).isNotNull();
        assertThat(TransactionHistoryItemResponse.from(onlyPhone).counterparty().phoneNumber()).isEqualTo("+972521234567");
        assertThat(TransactionHistoryItemResponse.from(HistoryFixtures.systemCredit(UUID.randomUUID(), UUID.randomUUID()))
                .counterparty()).isNull();
    }

    @Test
    void anEntryRefusesMissingMandatoryFieldsAndHasAReadableToString() {
        HistoryEntry entry = HistoryFixtures.pendingTransfer(UUID.randomUUID(), UUID.randomUUID());

        assertThat(entry.toString()).contains("TRANSFER").contains("PENDING").doesNotContain("Noam");
        assertThatThrownBy(() -> new HistoryEntry(null, entry.ownerWalletId(), entry.transactionId(), entry.occurredAt(),
                entry.amount(), entry.currency(), entry.transactionType(), entry.direction(), entry.status(), null, null,
                null, null, null)).isInstanceOf(NullPointerException.class);
    }
}
