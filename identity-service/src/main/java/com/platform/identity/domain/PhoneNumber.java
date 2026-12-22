package com.platform.identity.domain;

import com.platform.identity.domain.exception.InvalidRequestException;

import java.util.regex.Pattern;

/**
 * A phone number normalized to strict E.164 ({@code +<country code><number>}, 8 to 15 digits in total).
 *
 * <p>Separators (spaces, dashes, dots, parentheses) are stripped. A local Israeli mobile number
 * ({@code 05XXXXXXXX}) is rewritten to {@code +9725XXXXXXXX}. Anything else must already start with {@code +}: no
 * other region is ever guessed. The raw input is never echoed in an error and {@link #toString()} is masked, so a
 * phone number cannot leak through logs.
 */
public record PhoneNumber(String value) {

    private static final Pattern E164 = Pattern.compile("^\\+[1-9]\\d{7,14}$");
    private static final Pattern ISRAELI_LOCAL_MOBILE = Pattern.compile("^05\\d{8}$");
    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\-().]");
    private static final String FIELD = "phoneNumber";

    public PhoneNumber {
        boolean isNotE164 = value == null || !E164.matcher(value).matches();
        if (isNotE164) {
            throw invalid(FIELD);
        }
    }

    public static PhoneNumber of(String raw) {
        return of(raw, FIELD);
    }

    /** Same as {@link #of(String)} but names the request field or parameter in the error (for example {@code phone}). */
    public static PhoneNumber of(String raw, String field) {
        boolean isBlank = raw == null || raw.isBlank();
        if (isBlank) {
            throw InvalidRequestException.field(field, "must not be blank");
        }
        String compact = SEPARATORS.matcher(raw).replaceAll("");
        if (ISRAELI_LOCAL_MOBILE.matcher(compact).matches()) {
            compact = "+972" + compact.substring(1);
        }
        if (!E164.matcher(compact).matches()) {
            throw invalid(field);
        }
        return new PhoneNumber(compact);
    }

    /** Keeps the country prefix and the last two digits, for example {@code +97250*****67}. */
    public String masked() {
        int visibleHead = 6;
        int visibleTail = 2;
        return value.substring(0, visibleHead) + "*".repeat(value.length() - visibleHead - visibleTail)
                + value.substring(value.length() - visibleTail);
    }

    @Override
    public String toString() {
        return masked();
    }

    private static InvalidRequestException invalid(String field) {
        return InvalidRequestException.field(field, "must be a valid E.164 number, for example +972501234567");
    }
}
