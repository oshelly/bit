package com.platform.core.domain;

import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WalletTest {

    private static Money ils(String value) {
        return Money.ils(new BigDecimal(value));
    }

    @Test
    void newCustomerWalletStartsEmptyWithSurrogateId() {
        Wallet wallet = Wallet.newCustomerWallet("customer-1");

        assertThat(wallet.walletId()).isNotNull();
        assertThat(wallet.customerId()).isEqualTo("customer-1");
        assertThat(wallet.type()).isEqualTo(WalletType.CUSTOMER);
        assertThat(wallet.balance().isZero()).isTrue();
        assertThat(wallet.currency()).isEqualTo("ILS");
    }

    @Test
    void walletIdIsDecoupledFromCustomerId() {
        assertThat(Wallet.newCustomerWallet("customer-1").walletId())
                .isNotEqualTo(Wallet.newCustomerWallet("customer-1").walletId());
    }

    @Test
    void creditIncreasesBalanceAndKeepsOriginalImmutable() {
        Wallet wallet = Wallet.newCustomerWallet("customer-1");

        Wallet credited = wallet.credit(ils("10"));

        assertThat(credited.balance()).isEqualTo(ils("10"));
        assertThat(wallet.balance().isZero()).isTrue();
    }

    @Test
    void customerWalletCannotGoNegative() {
        Wallet wallet = Wallet.newCustomerWallet("customer-1").credit(ils("5"));

        assertThatThrownBy(() -> wallet.debit(ils("5.0001")))
                .isInstanceOf(BusinessRuleException.class)
                .extracting(e -> ((BusinessRuleException) e).errorCode())
                .isEqualTo(ErrorCode.INSUFFICIENT_FUNDS);
        assertThat(wallet.debit(ils("5")).balance().isZero()).isTrue();
    }

    @Test
    void fundingWalletMayGoNegative() {
        Wallet funding = Wallet.fundingWallet(FundingWallets.walletIdForShard(0), 0);

        assertThat(funding.type()).isEqualTo(WalletType.SYSTEM_FUNDING);
        assertThat(funding.debit(ils("100")).balance()).isEqualTo(ils("-100"));
    }

    @Test
    void creditAndDebitRequirePositiveAmounts() {
        Wallet wallet = Wallet.newCustomerWallet("customer-1").credit(ils("5"));

        assertThatThrownBy(() -> wallet.credit(ils("0"))).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> wallet.debit(ils("-1"))).isInstanceOf(RuntimeException.class);
    }
}
