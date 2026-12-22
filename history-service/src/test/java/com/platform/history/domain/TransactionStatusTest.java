package com.platform.history.domain;

import com.platform.history.domain.exception.BusinessRuleException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransactionStatusTest {

    @Test
    void pendingMayMoveToCompletedOrFailed() {
        assertThat(TransactionStatus.PENDING.transitionTo(TransactionStatus.COMPLETED))
                .isEqualTo(TransactionStatus.COMPLETED);
        assertThat(TransactionStatus.PENDING.transitionTo(TransactionStatus.FAILED))
                .isEqualTo(TransactionStatus.FAILED);
    }

    @Test
    void terminalStatesAreFinal() {
        for (TransactionStatus terminal : new TransactionStatus[]{TransactionStatus.COMPLETED, TransactionStatus.FAILED}) {
            assertThat(terminal.isTerminal()).isTrue();
            for (TransactionStatus target : TransactionStatus.values()) {
                assertThat(terminal.canTransitionTo(target)).isFalse();
                assertThatThrownBy(() -> terminal.transitionTo(target)).isInstanceOf(BusinessRuleException.class);
            }
        }
    }

    @Test
    void pendingCannotTransitionToItself() {
        assertThat(TransactionStatus.PENDING.isTerminal()).isFalse();
        assertThatThrownBy(() -> TransactionStatus.PENDING.transitionTo(TransactionStatus.PENDING))
                .isInstanceOf(BusinessRuleException.class);
    }
}
