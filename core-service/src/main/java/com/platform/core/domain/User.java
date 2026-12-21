package com.platform.core.domain;

import com.platform.core.domain.exception.InvalidRequestException;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;

/** A registered user. {@link #toString()} never prints the password hash and only prints a masked phone number. */
public record User(UUID userId, PhoneNumber phoneNumber, String fullName, String passwordHash, ZoneId timeZone,
                   Instant createdAt) {

    public static final int MAX_FULL_NAME_LENGTH = 120;

    public User {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(phoneNumber, "phoneNumber");
        Objects.requireNonNull(fullName, "fullName");
        Objects.requireNonNull(passwordHash, "passwordHash");
        Objects.requireNonNull(timeZone, "timeZone");
    }

    public static User newUser(PhoneNumber phoneNumber, String fullName, String passwordHash, ZoneId timeZone) {
        return new User(UUID.randomUUID(), phoneNumber, requireFullName(fullName), passwordHash, timeZone, Instant.now());
    }

    public static String requireFullName(String fullName) {
        if (fullName == null || fullName.isBlank()) {
            throw InvalidRequestException.field("fullName", "must not be blank");
        }
        String trimmed = fullName.strip();
        if (trimmed.length() > MAX_FULL_NAME_LENGTH) {
            throw InvalidRequestException.field("fullName", "must be at most " + MAX_FULL_NAME_LENGTH + " characters");
        }
        return trimmed;
    }

    @Override
    public String toString() {
        return "User[userId=" + userId + ", phoneNumber=" + phoneNumber.masked() + "]";
    }
}
