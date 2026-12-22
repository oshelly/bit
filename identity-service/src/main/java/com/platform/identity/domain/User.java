package com.platform.identity.domain;

import com.platform.identity.domain.exception.InvalidRequestException;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;

/** A registered user. {@link #toString()} never prints the password hash and only prints a masked phone number. */
public record User(UUID userId, PhoneNumber phoneNumber, String fullName, String passwordHash, ZoneId timeZone,
                   UserStatus status, Instant createdAt, Instant activatedAt) {

    public static final int MAX_FULL_NAME_LENGTH = 120;
    public static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Jerusalem");

    public User {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(phoneNumber, "phoneNumber");
        Objects.requireNonNull(fullName, "fullName");
        Objects.requireNonNull(passwordHash, "passwordHash");
        Objects.requireNonNull(timeZone, "timeZone");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    /** A freshly registered user always starts in {@link UserStatus#PROVISIONING}. */
    public static User newUser(PhoneNumber phoneNumber, String fullName, String passwordHash, ZoneId timeZone) {
        return new User(UUID.randomUUID(), phoneNumber, requireFullName(fullName), passwordHash, timeZone,
                UserStatus.PROVISIONING, Instant.now(), null);
    }

    public User activate(Instant at) {
        return new User(userId, phoneNumber, fullName, passwordHash, timeZone, status.activate(), createdAt, at);
    }

    public static String requireFullName(String fullName) {
        boolean isFullNameBlank = fullName == null || fullName.isBlank();
        if (isFullNameBlank) {
            throw InvalidRequestException.field("fullName", "must not be blank");
        }
        String trimmed = fullName.strip();
        if (trimmed.length() > MAX_FULL_NAME_LENGTH) {
            throw InvalidRequestException.field("fullName", "must be at most " + MAX_FULL_NAME_LENGTH + " characters");
        }
        return trimmed;
    }

    /** Accepts only exact IANA region ids ({@code null} means the default); offsets and variants are rejected. */
    public static ZoneId parseTimeZone(String raw) {
        if (raw == null) {
            return DEFAULT_ZONE;
        }
        if (!ZoneId.getAvailableZoneIds().contains(raw)) {
            throw InvalidRequestException.unsupportedValue("timeZone", raw, "an IANA time zone id such as Asia/Jerusalem");
        }
        return ZoneId.of(raw);
    }

    @Override
    public String toString() {
        return "User[userId=" + userId + ", phoneNumber=" + phoneNumber.masked() + ", status=" + status + "]";
    }
}
