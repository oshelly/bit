package com.platform.core.domain;

import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WalletTest {

    private static final UUID USER = UUID.randomUUID();

    private static Money ils(String value) {
        return Money.ils(new BigDecimal(value));
    }

    @Test
    void newCustomerWalletStartsEmptyWithSurrogateId() {
        Wallet wallet = Wallet.newCustomerWallet(USER);

        assertThat(wallet.walletId()).isNotNull();
        assertThat(wallet.userId()).isEqualTo(USER);
        assertThat(wallet.type()).isEqualTo(WalletType.CUSTOMER);
        assertThat(wallet.balance().isZero()).isTrue();
        assertThat(wallet.currency()).isEqualTo("ILS");
    }

    @Test
    void newCustomerWalletDefaultsToJerusalemTimeZone() {
        assertThat(Wallet.newCustomerWallet(USER).timeZone()).isEqualTo(ZoneId.of("Asia/Jerusalem"));
    }

    @Test
    void newCustomerWalletKeepsTheRequestedTimeZone() {
        Wallet wallet = Wallet.newCustomerWallet(USER, ZoneId.of("America/New_York"));

        assertThat(wallet.timeZone()).isEqualTo(ZoneId.of("America/New_York"));
        assertThat(wallet.credit(ils("1")).timeZone()).isEqualTo(ZoneId.of("America/New_York"));
    }

    @Test
    void fundingWalletUsesTheDefaultTimeZone() {
        assertThat(Wallet.fundingWallet(FundingWallets.walletIdForShard(0), 0).timeZone())
                .isEqualTo(DailyLimit.DEFAULT_ZONE);
    }

    @Test
    void parseTimeZoneDefaultsWhenAbsent() {
        assertThat(Wallet.parseTimeZone(null)).isEqualTo(DailyLimit.DEFAULT_ZONE);
    }

    @Test
    void parseTimeZoneAcceptsIanaRegionIds() {
        assertThat(Wallet.parseTimeZone("America/New_York")).isEqualTo(ZoneId.of("America/New_York"));
        assertThat(Wallet.parseTimeZone("Asia/Tokyo")).isEqualTo(ZoneId.of("Asia/Tokyo"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "Mars/Base", "+02:00", "UTC+2", "GMT+2", "asia/jerusalem", "Asia/Jerusalem\n"})
    void parseTimeZoneRejectsEverythingThatIsNotAnIanaRegionId(String raw) {
        assertThatThrownBy(() -> Wallet.parseTimeZone(raw))
                .isInstanceOfSatisfying(InvalidRequestException.class,
                        e -> assertThat(e.errors()).containsKey("timeZone"));
    }

    @Test
    void walletRejectsNullTimeZone() {
        assertThatThrownBy(() -> new Wallet(UUID.randomUUID(), UUID.randomUUID(), WalletType.CUSTOMER, Money.zero(), 0L,
                Instant.now(), null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void walletIdIsDecoupledFromUserId() {
        assertThat(Wallet.newCustomerWallet(USER).walletId())
                .isNotEqualTo(Wallet.newCustomerWallet(USER).walletId());
    }

    @Test
    void creditIncreasesBalanceAndKeepsOriginalImmutable() {
        Wallet wallet = Wallet.newCustomerWallet(USER);

        Wallet credited = wallet.credit(ils("10"));

        assertThat(credited.balance()).isEqualTo(ils("10"));
        assertThat(wallet.balance().isZero()).isTrue();
    }

    @Test
    void customerWalletCannotGoNegative() {
        Wallet wallet = Wallet.newCustomerWallet(USER).credit(ils("5"));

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
        Wallet wallet = Wallet.newCustomerWallet(USER).credit(ils("5"));

        assertThatThrownBy(() -> wallet.credit(ils("0"))).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> wallet.debit(ils("-1"))).isInstanceOf(RuntimeException.class);
    }

    @Test
    void fundingWalletHasNoUser() {
        assertThat(Wallet.fundingWallet(FundingWallets.walletIdForShard(0), 0).userId()).isNull();
    }

    @Test
    void customerWalletRequiresAUser() {
        assertThatThrownBy(() -> new Wallet(UUID.randomUUID(), null, WalletType.CUSTOMER, Money.zero(), 0L,
                Instant.now(), DailyLimit.DEFAULT_ZONE)).isInstanceOf(NullPointerException.class);
    }
}
