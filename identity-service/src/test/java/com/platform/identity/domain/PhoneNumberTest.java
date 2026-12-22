package com.platform.identity.domain;

import com.platform.identity.domain.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PhoneNumberTest {

    @ParameterizedTest
    @CsvSource({
            "+972501234567, +972501234567",
            "+1 (415) 555-2671, +14155552671",
            "+44 20 7946 0958, +442079460958",
            "'  +972-50-123-4567 ', +972501234567",
            "0501234567, +972501234567",
            "050-123-4567, +972501234567",
            "052 123 4567, +972521234567"
    })
    void normalizesToE164(String raw, String expected) {
        assertThat(PhoneNumber.of(raw).value()).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"+1234567", "+9725012345678901", "972501234567", "+0501234567", "+97250abc4567",
            "0123456789", "05012345", "050123456789", "++972501234567", "+972 5O1234567", "phone"})
    void rejectsAnythingThatIsNotStrictE164AfterLocalIsraeliNormalization(String raw) {
        assertThatThrownBy(() -> PhoneNumber.of(raw))
                .isInstanceOf(InvalidRequestException.class)
                .satisfies(e -> {
                    InvalidRequestException ex = (InvalidRequestException) e;
                    assertThat(ex.detail()).startsWith("phoneNumber:");
                    assertThat(ex.errors()).containsKey("phoneNumber");
                });
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void rejectsBlank(String raw) {
        assertThatThrownBy(() -> PhoneNumber.of(raw)).isInstanceOf(InvalidRequestException.class)
                .satisfies(e -> assertThat(((InvalidRequestException) e).detail()).startsWith("phoneNumber:"));
    }

    @Test
    void errorMessageNeverEchoesTheRawValue() {
        assertThatThrownBy(() -> PhoneNumber.of("+97250SECRET99"))
                .isInstanceOf(InvalidRequestException.class)
                .satisfies(e -> assertThat(((InvalidRequestException) e).detail()).doesNotContain("SECRET"));
    }

    @Test
    void maskHidesTheMiddleDigits() {
        assertThat(PhoneNumber.of("+972501234567").masked()).isEqualTo("+97250*****67");
        assertThat(PhoneNumber.of("+972501234567").masked()).doesNotContain("1234");
    }

    @Test
    void equalNumbersAreEqualAndToStringIsMasked() {
        assertThat(PhoneNumber.of("0501234567")).isEqualTo(PhoneNumber.of("+972501234567"));
        assertThat(PhoneNumber.of("+972501234567").toString()).doesNotContain("501234567");
    }
}
