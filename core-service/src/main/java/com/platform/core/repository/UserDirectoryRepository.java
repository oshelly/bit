package com.platform.core.repository;

import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/** The only door to {@code wallet.user_directory}, the wallet side's replica of identity data. */
public interface UserDirectoryRepository extends Repository<UserDirectoryRow, UUID> {

    @Modifying
    @Query("""
            INSERT INTO wallet.user_directory (user_id, phone_number, full_name, time_zone, synced_at)
            VALUES (:userId, :phoneNumber, :fullName, :timeZone, :syncedAt)
            ON CONFLICT (user_id) DO UPDATE SET
                phone_number = EXCLUDED.phone_number,
                full_name = EXCLUDED.full_name,
                time_zone = EXCLUDED.time_zone,
                synced_at = EXCLUDED.synced_at
            """)
    int upsert(@Param("userId") UUID userId, @Param("phoneNumber") String phoneNumber,
               @Param("fullName") String fullName, @Param("timeZone") String timeZone,
               @Param("syncedAt") OffsetDateTime syncedAt);

    Optional<UserDirectoryRow> findById(UUID userId);

    Optional<UserDirectoryRow> findByPhoneNumber(String phoneNumber);
}
