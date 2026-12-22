package com.platform.core.domain;

import com.platform.core.domain.exception.InvalidRequestException;

import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;

/**
 * A user registered on the identity side (consumed from {@code identity.users.events}). Validated on construction so
 * a malformed record fails fast and is routed to the dead-letter topic instead of provisioning a broken wallet.
 */
public record UserRegisteredEvent(UUID userId, PhoneNumber phoneNumber, String fullName, ZoneId timeZone) {

    public static final String EVENT_TYPE = "USER_REGISTERED";

    public UserRegisteredEvent {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(phoneNumber, "phoneNumber");
        Objects.requireNonNull(fullName, "fullName");
        Objects.requireNonNull(timeZone, "timeZone");
    }

    /** Builds the event from the raw payload fields; any invalid field raises an {@link InvalidRequestException}. */
    public static UserRegisteredEvent of(UUID userId, String rawPhone, String rawFullName, String rawTimeZone) {
        if (userId == null) {
            throw InvalidRequestException.field("userId", "must not be null");
        }
        return new UserRegisteredEvent(userId, PhoneNumber.of(rawPhone), requireFullName(rawFullName),
                Wallet.parseTimeZone(rawTimeZone));
    }

    private static String requireFullName(String fullName) {
        boolean isFullNameBlank = fullName == null || fullName.isBlank();
        if (isFullNameBlank) {
            throw InvalidRequestException.field("fullName", "must not be blank");
        }
        String trimmed = fullName.strip();
        if (trimmed.length() > 120) {
            throw InvalidRequestException.field("fullName", "must be at most 120 characters");
        }
        return trimmed;
    }

    @Override
    public String toString() {
        return "UserRegisteredEvent[userId=" + userId + ", phoneNumber=" + phoneNumber.masked() + "]";
    }
}
