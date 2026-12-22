package com.platform.identity.domain;

import com.platform.identity.domain.exception.InvalidRequestException;

import java.nio.charset.StandardCharsets;

/** Password length rules. BCrypt ignores bytes past 72, so a longer password is rejected instead of truncated. */
public final class PasswordPolicy {

    public static final int MIN_BYTES = 8;
    public static final int MAX_BYTES = 72;

    private PasswordPolicy() {
    }

    public static void validate(String password) {
        boolean isPasswordBlank = password == null || password.isBlank();
        if (isPasswordBlank) {
            throw tooShortOrLong();
        }
        int bytes = password.getBytes(StandardCharsets.UTF_8).length;
        boolean isLengthOutOfRange = bytes < MIN_BYTES || bytes > MAX_BYTES;
        if (isLengthOutOfRange) {
            throw tooShortOrLong();
        }
    }

    private static InvalidRequestException tooShortOrLong() {
        return InvalidRequestException.field("password", "must be between " + MIN_BYTES + " and " + MAX_BYTES + " bytes");
    }
}
