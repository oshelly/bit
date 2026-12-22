package com.platform.identity.domain;

import com.platform.identity.domain.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordPolicyTest {

    @Test
    void acceptsEightToSeventyTwoBytes() {
        assertThatCode(() -> PasswordPolicy.validate("a".repeat(8))).doesNotThrowAnyException();
        assertThatCode(() -> PasswordPolicy.validate("a".repeat(72))).doesNotThrowAnyException();
    }

    @Test
    void rejectsTooShortWithoutEchoingThePassword() {
        assertThatThrownBy(() -> PasswordPolicy.validate("short12"))
                .isInstanceOf(InvalidRequestException.class)
                .satisfies(e -> {
                    InvalidRequestException ex = (InvalidRequestException) e;
                    org.assertj.core.api.Assertions.assertThat(ex.detail())
                            .isEqualTo("password: must be between 8 and 72 bytes");
                    org.assertj.core.api.Assertions.assertThat(ex.errors())
                            .containsEntry("password", "must be between 8 and 72 bytes");
                });
    }

    @Test
    void rejectsMoreThanSeventyTwoBytesBecauseBcryptTruncates() {
        assertThatThrownBy(() -> PasswordPolicy.validate("a".repeat(73))).isInstanceOf(InvalidRequestException.class);
        // 37 two-byte characters are 74 bytes although only 37 characters long.
        assertThatThrownBy(() -> PasswordPolicy.validate("é".repeat(37))).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rejectsNullAndBlank() {
        assertThatThrownBy(() -> PasswordPolicy.validate(null)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> PasswordPolicy.validate("        ")).isInstanceOf(InvalidRequestException.class);
    }
}
