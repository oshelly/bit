package com.platform.history.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TransactionDirectionTest {

    @Test
    void callerAsSourceIsOutgoing() {
        assertThat(TransactionDirection.of(true, false)).isEqualTo(TransactionDirection.OUTGOING);
    }

    @Test
    void callerAsTargetOfAUserIsIncoming() {
        assertThat(TransactionDirection.of(false, false)).isEqualTo(TransactionDirection.INCOMING);
    }

    @Test
    void callerAsTargetOfAFundingWalletIsASystemCredit() {
        assertThat(TransactionDirection.of(false, true)).isEqualTo(TransactionDirection.SYSTEM_CREDIT);
    }

    @Test
    void pageResultComputesTotalPages() {
        assertThat(new PageResult<>(java.util.List.of(), 0, 20, 41).totalPages()).isEqualTo(3);
        assertThat(new PageResult<>(java.util.List.of(), 0, 20, 0).totalPages()).isZero();
    }
}
