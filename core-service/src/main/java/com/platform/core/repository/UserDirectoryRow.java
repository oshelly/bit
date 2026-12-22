package com.platform.core.repository;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Spring Data JDBC mapping of {@code wallet.user_directory} (V1__user_directory.sql). */
@Table(schema = "wallet", value = "user_directory")
public record UserDirectoryRow(
        @Id UUID userId,
        String phoneNumber,
        String fullName,
        String timeZone,
        OffsetDateTime syncedAt) {
}
