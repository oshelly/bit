package com.platform.core.domain;

import com.platform.core.domain.exception.InvalidRequestException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/** Immutable monetary amount. Scale is fixed at 4 (NUMERIC(19,4)); {@code ILS} is the only supported currency. */
public final class Money implements Comparable<Money> {

    public static final String ILS = "ILS";
    public static final int SCALE = 4;
    private static final BigDecimal MAX_ABSOLUTE = new BigDecimal("1000000000000");

    private final BigDecimal amount;
    private final String currency;

    private Money(BigDecimal amount, String currency) {
        this.amount = amount;
        this.currency = currency;
    }

    public static Money ils(BigDecimal amount) {
        return of(amount, ILS);
    }

    public static Money ils(String amount) {
        try {
            return of(new BigDecimal(amount), ILS);
        } catch (NumberFormatException e) {
            throw InvalidRequestException.field("amount", "must be a valid decimal number");
        }
    }

    public static Money zero() {
        return new Money(BigDecimal.ZERO.setScale(SCALE, RoundingMode.UNNECESSARY), ILS);
    }

    public static Money of(BigDecimal amount, String currency) {
        if (amount == null) {
            throw InvalidRequestException.field("amount", "must not be null");
        }
        if (currency == null) {
            throw InvalidRequestException.field("currency", "must not be null");
        }
        if (!ILS.equals(currency)) {
            throw InvalidRequestException.unsupportedValue("currency", currency, ILS);
        }
        BigDecimal normalized = amount.stripTrailingZeros();
        if (normalized.scale() > SCALE) {
            throw InvalidRequestException.field("amount", "must have at most " + SCALE + " decimal places");
        }
        if (normalized.abs().compareTo(MAX_ABSOLUTE) >= 0) {
            throw InvalidRequestException.field("amount", "must be less than " + MAX_ABSOLUTE.toPlainString());
        }
        return new Money(amount.setScale(SCALE, RoundingMode.UNNECESSARY), currency);
    }

    public BigDecimal amount() {
        return amount;
    }

    public String currency() {
        return currency;
    }

    public Money add(Money other) {
        return new Money(amount.add(other.amount).setScale(SCALE, RoundingMode.HALF_EVEN), currency);
    }

    public Money subtract(Money other) {
        return new Money(amount.subtract(other.amount).setScale(SCALE, RoundingMode.HALF_EVEN), currency);
    }

    public Money negate() {
        return new Money(amount.negate(), currency);
    }

    public Money requirePositive() {
        if (!isPositive()) {
            throw InvalidRequestException.field("amount", "must be greater than 0");
        }
        return this;
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    public boolean isZero() {
        return amount.signum() == 0;
    }

    @Override
    public int compareTo(Money other) {
        return amount.compareTo(other.amount);
    }

    @Override
    public boolean equals(Object candidate) {
        if (!(candidate instanceof Money other)) {
            return false;
        }
        boolean hasSameAmount = amount.compareTo(other.amount) == 0;
        return hasSameAmount && currency.equals(other.currency);
    }

    @Override
    public int hashCode() {
        return Objects.hash(amount.stripTrailingZeros(), currency);
    }

    @Override
    public String toString() {
        return amount.toPlainString() + " " + currency;
    }
}
