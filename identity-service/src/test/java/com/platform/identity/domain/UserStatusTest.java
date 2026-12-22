package com.platform.identity.domain;

import com.platform.identity.domain.exception.BusinessRuleException;
import com.platform.identity.domain.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserStatusTest {

    @Test
    void provisioningActivatesToActive() {
        assertThat(UserStatus.PROVISIONING.activate()).isEqualTo(UserStatus.ACTIVE);
    }

    @Test
    void activeIsTerminalAndCannotBeActivatedAgain() {
        assertThatThrownBy(UserStatus.ACTIVE::activate)
                .isInstanceOf(BusinessRuleException.class)
                .satisfies(e -> assertThat(((BusinessRuleException) e).errorCode()).isEqualTo(ErrorCode.INVALID_STATE_TRANSITION));
    }
}
