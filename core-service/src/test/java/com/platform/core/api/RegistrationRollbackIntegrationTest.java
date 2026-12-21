package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.UserFixture;
import com.platform.core.domain.exception.ExternalDependencyException;
import com.platform.core.service.DepositService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.startsWith;

/** User, wallet and credit are one ACID unit: when the credit fails, nothing of the registration survives. */
@TestPropertySource(properties = "app.wallet.initial-balance=1000.0000")
class RegistrationRollbackIntegrationTest extends AbstractAuthIntegrationTest {

    @MockitoSpyBean
    private DepositService spiedDepositService;

    @Test
    void aFailedCreditRollsBackTheUserAndTheWalletAndTheSamePhoneCanRegisterAfterwards() {
        String phone = UserFixture.randomPhone();
        Mockito.doThrow(com.platform.core.domain.exception.ExternalDependencyException.unavailable())
                .when(spiedDepositService).deposit(any(), any(), startsWith("registration-credit:"));

        ResponseEntity<JsonNode> failed = register(phone);

        assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE phone_number = ?", Integer.class, phone)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallets w WHERE w.user_id IS NOT NULL AND NOT EXISTS "
                + "(SELECT 1 FROM users u WHERE u.user_id = w.user_id)", Integer.class)).isZero();

        Mockito.reset(spiedDepositService);
        ResponseEntity<JsonNode> retried = register(phone);

        assertThat(retried.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retried.getBody().path("balance").decimalValue()).isEqualByComparingTo("1000");
    }
}
