package com.platform.identity.repository;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Spring Data JDBC mapping of {@code identity.users} (V1__identity_users.sql). */
@Table(schema = "identity", value = "users")
public record UserRow(
        @Id UUID userId,
        String phoneNumber,
        String fullName,
        String passwordHash,
        String timeZone,
        String status,
        OffsetDateTime createdAt,
        OffsetDateTime activatedAt) {
}
