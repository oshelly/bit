package com.platform.core.domain;

import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransferRulesTest {

    @Test
    void sameCurrencyIsAccepted() {
        assertThatCode(() -> TransferRules.requireSameCurrency("ILS", "ILS")).doesNotThrowAnyException();
    }

    @Test
    void differentCurrenciesAreRejectedWithBothCurrenciesNamed() {
        assertThatThrownBy(() -> TransferRules.requireSameCurrency("ILS", "USD"))
                .isInstanceOfSatisfying(BusinessRuleException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo(ErrorCode.CURRENCY_MISMATCH);
                    assertThat(e.detail()).isEqualTo(
                            "Cannot transfer between different currencies: source is 'ILS' and target is 'USD'");
                });
    }

    @Test
    void walletOverloadComparesWalletCurrencies() {
        Wallet source = Wallet.newCustomerWallet("customer-1");
        Wallet target = Wallet.newCustomerWallet("customer-2");

        assertThatCode(() -> TransferRules.requireSameCurrency(source, target)).doesNotThrowAnyException();
    }
}
