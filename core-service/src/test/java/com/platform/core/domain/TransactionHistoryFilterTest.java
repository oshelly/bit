package com.platform.core.domain;

import com.platform.core.domain.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransactionHistoryFilterTest {

    private static final Instant EARLY = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant LATE = Instant.parse("2026-12-31T23:59:59Z");

    @Test
    void everyCriterionIsOptional() {
        TransactionHistoryFilter filter = TransactionHistoryFilter.of(null, null, null, null);

        assertThat(filter.from()).isNull();
        assertThat(filter.to()).isNull();
        assertThat(filter.type()).isNull();
        assertThat(filter.status()).isNull();
        assertThat(filter).isEqualTo(TransactionHistoryFilter.none());
    }

    @Test
    void validRangeAndCriteriaAreKept() {
        TransactionHistoryFilter filter = TransactionHistoryFilter.of(EARLY, LATE, TransactionType.TRANSFER,
                TransactionStatus.COMPLETED);

        assertThat(filter.from()).isEqualTo(EARLY);
        assertThat(filter.to()).isEqualTo(LATE);
        assertThat(filter.type()).isEqualTo(TransactionType.TRANSFER);
        assertThat(filter.status()).isEqualTo(TransactionStatus.COMPLETED);
    }

    @Test
    void onlyOneBoundIsAccepted() {
        assertThat(TransactionHistoryFilter.of(EARLY, null, null, null).to()).isNull();
        assertThat(TransactionHistoryFilter.of(null, LATE, null, null).from()).isNull();
    }

    @Test
    void fromEqualToToIsAccepted() {
        assertThat(TransactionHistoryFilter.of(EARLY, EARLY, null, null).from()).isEqualTo(EARLY);
    }

    @Test
    void fromAfterToIsAnInvalidRequestNamingTheField() {
        assertThatThrownBy(() -> TransactionHistoryFilter.of(LATE, EARLY, null, null))
                .isInstanceOfSatisfying(InvalidRequestException.class, e -> {
                    assertThat(e.detail()).contains("from").contains("to");
                    assertThat(e.errors()).containsKey("from");
                });
    }
}
