package com.platform.core.domain;

import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransferCommandTest {

    @Test
    void validCommandKeepsItsFields() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        TransferCommand command = TransferCommand.of(a, b, Money.ils("10"));

        assertThat(command.sourceWalletId()).isEqualTo(a);
        assertThat(command.targetWalletId()).isEqualTo(b);
        assertThat(command.amount()).isEqualTo(Money.ils("10"));
    }

    @Test
    void selfTransferIsABusinessRuleViolation() {
        UUID a = UUID.randomUUID();

        assertThatThrownBy(() -> TransferCommand.of(a, a, Money.ils("10")))
                .isInstanceOf(BusinessRuleException.class)
                .extracting(e -> ((BusinessRuleException) e).errorCode())
                .isEqualTo(ErrorCode.SELF_TRANSFER_NOT_ALLOWED);
    }

    @Test
    void nonPositiveAmountAndMissingIdsAreInvalidRequests() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        assertThatThrownBy(() -> TransferCommand.of(a, b, Money.ils("0"))).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> TransferCommand.of(a, b, Money.ils("-1"))).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> TransferCommand.of(null, b, Money.ils("1"))).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> TransferCommand.of(a, null, Money.ils("1"))).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> TransferCommand.of(a, b, null)).isInstanceOf(InvalidRequestException.class);
    }
}
