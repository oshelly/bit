package com.platform.core.domain;

import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.domain.exception.PlatformException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MoneyTest {

    @Test
    void normalizesAmountToScaleFour() {
        Money money = Money.ils(new BigDecimal("12.5"));

        assertThat(money.amount()).isEqualByComparingTo("12.5000");
        assertThat(money.amount().scale()).isEqualTo(4);
        assertThat(money.currency()).isEqualTo("ILS");
    }

    @Test
    void rejectsMoreThanFourDecimalPlacesInsteadOfRounding() {
        assertThatThrownBy(() -> Money.ils(new BigDecimal("1.00001")))
                .isInstanceOf(InvalidRequestException.class)
                .extracting(e -> ((PlatformException) e).errorCode())
                .isEqualTo(ErrorCode.INVALID_REQUEST);
    }

    @Test
    void acceptsTrailingZerosBeyondScaleFour() {
        assertThat(Money.ils(new BigDecimal("1.500000")).amount()).isEqualByComparingTo("1.5");
    }

    @Test
    void rejectsAmountsThatCouldOverflowTheDatabaseColumn() {
        assertThatThrownBy(() -> Money.ils(new BigDecimal("1000000000000.0000")))
                .isInstanceOf(InvalidRequestException.class);
        assertThat(Money.ils(new BigDecimal("999999999999.9999")).isPositive()).isTrue();
    }

    @Test
    void rejectsNullAmount() {
        assertThatThrownBy(() -> Money.ils((BigDecimal) null)).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rejectsUnsupportedCurrency() {
        assertThatThrownBy(() -> Money.of(BigDecimal.ONE, "USD")).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void requirePositiveRejectsZeroAndNegative() {
        assertThatThrownBy(() -> Money.ils(BigDecimal.ZERO).requirePositive())
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> Money.ils(new BigDecimal("-1")).requirePositive())
                .isInstanceOf(InvalidRequestException.class);
        assertThat(Money.ils(new BigDecimal("0.0001")).requirePositive().isPositive()).isTrue();
    }

    @Test
    void arithmeticIsExactAndKeepsScale() {
        Money a = Money.ils(new BigDecimal("0.1"));
        Money b = Money.ils(new BigDecimal("0.2"));

        assertThat(a.add(b).amount()).isEqualByComparingTo("0.3000");
        assertThat(a.add(b).amount().scale()).isEqualTo(4);
        assertThat(b.subtract(a).amount()).isEqualByComparingTo("0.1");
        assertThat(a.negate().amount()).isEqualByComparingTo("-0.1");
        assertThat(a.add(a.negate()).isZero()).isTrue();
    }

    @Test
    void equalityIgnoresInputScale() {
        assertThat(Money.ils(new BigDecimal("5"))).isEqualTo(Money.ils(new BigDecimal("5.0000")));
        assertThat(Money.ils(new BigDecimal("5")).hashCode()).isEqualTo(Money.ils(new BigDecimal("5.00")).hashCode());
    }
}
