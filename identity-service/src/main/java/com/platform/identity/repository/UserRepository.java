package com.platform.identity.repository;

import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/** The only door to {@code identity.users}. */
public interface UserRepository extends Repository<UserRow, UUID> {

    /** @return 1 when inserted, 0 when the phone number is already registered */
    @Modifying
    @Query("""
            INSERT INTO identity.users (user_id, phone_number, full_name, password_hash, time_zone, status, created_at)
            VALUES (:userId, :phoneNumber, :fullName, :passwordHash, :timeZone, :status, :createdAt)
            ON CONFLICT (phone_number) DO NOTHING
            """)
    int insertIfAbsent(@Param("userId") UUID userId, @Param("phoneNumber") String phoneNumber,
                       @Param("fullName") String fullName, @Param("passwordHash") String passwordHash,
                       @Param("timeZone") String timeZone, @Param("status") String status,
                       @Param("createdAt") OffsetDateTime createdAt);

    Optional<UserRow> findById(UUID userId);

    Optional<UserRow> findByPhoneNumber(String phoneNumber);

    /** Guarded transition: only a PROVISIONING user can become ACTIVE, so a redelivered confirmation changes nothing. */
    @Modifying
    @Query("""
            UPDATE identity.users
            SET status = 'ACTIVE', activated_at = :activatedAt
            WHERE user_id = :userId AND status = 'PROVISIONING'
            """)
    int activateIfProvisioning(@Param("userId") UUID userId, @Param("activatedAt") OffsetDateTime activatedAt);
}
