package com.platform.core.domain;

import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentRequestStatusTest {

    private static PaymentRequest pending() {
        return PaymentRequest.pending(UUID.randomUUID(), UUID.randomUUID(), Money.ils("10"), "lunch", "k", "h");
    }

    @Test
    void pendingCanBecomeAcceptedOrRejected() {
        assertThat(PaymentRequestStatus.PENDING.canTransitionTo(PaymentRequestStatus.ACCEPTED)).isTrue();
        assertThat(PaymentRequestStatus.PENDING.canTransitionTo(PaymentRequestStatus.REJECTED)).isTrue();
        assertThat(PaymentRequestStatus.PENDING.canTransitionTo(PaymentRequestStatus.PENDING)).isFalse();
    }

    @Test
    void terminalStatesAreFinal() {
        for (PaymentRequestStatus terminal : new PaymentRequestStatus[]{PaymentRequestStatus.ACCEPTED, PaymentRequestStatus.REJECTED}) {
            for (PaymentRequestStatus target : PaymentRequestStatus.values()) {
                assertThat(terminal.canTransitionTo(target)).isFalse();
            }
        }
    }

    @Test
    void invalidTransitionIsAnInvalidStateTransitionError() {
        assertThatThrownBy(() -> PaymentRequestStatus.REJECTED.transitionTo(PaymentRequestStatus.ACCEPTED))
                .isInstanceOfSatisfying(BusinessRuleException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE_TRANSITION));
    }

    @Test
    void acceptedLinksTheTransactionAndStampsResolution() {
        UUID transactionId = UUID.randomUUID();
        PaymentRequest accepted = pending().accepted(transactionId);

        assertThat(accepted.status()).isEqualTo(PaymentRequestStatus.ACCEPTED);
        assertThat(accepted.transactionId()).isEqualTo(transactionId);
        assertThat(accepted.resolvedAt()).isNotNull();
    }

    @Test
    void rejectedHasNoTransaction() {
        PaymentRequest rejected = pending().rejected();

        assertThat(rejected.status()).isEqualTo(PaymentRequestStatus.REJECTED);
        assertThat(rejected.transactionId()).isNull();
        assertThat(rejected.resolvedAt()).isNotNull();
    }

    @Test
    void aResolvedRequestCannotBeResolvedAgain() {
        assertThatThrownBy(() -> pending().rejected().accepted(UUID.randomUUID()))
                .isInstanceOf(BusinessRuleException.class);
    }
}
