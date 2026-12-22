package com.platform.identity.api.dto;

import com.platform.identity.service.RegistrationResult;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "The created user (status `PROVISIONING` until the wallet is ready) and an access token.")
public record RegisterResponse(
        @Schema(description = "Id of the new user.", example = "3f2b8c1e-5d4a-4e7b-9c1a-0b6d2e8f4a71") UUID userId,
        @Schema(description = "Normalized international phone number.", example = "+972501234567") String phoneNumber,
        @Schema(description = "Full name as stored.", example = "Dana Levi") String fullName,
        @Schema(description = "IANA time zone of the user.", example = "Asia/Jerusalem") String timeZone,
        @Schema(description = "Provisioning state: `PROVISIONING` right after registration, `ACTIVE` once the wallet exists. "
                + "Poll `GET /api/v1/users/me` to observe the transition.", example = "PROVISIONING") String status,
        @Schema(description = "Access token; use it in **Authorize** / `Authorization: Bearer`.",
                example = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIuLi4ifQ.signature") String token,
        @Schema(description = "Instant after which the token is rejected (UTC).", example = "2026-12-21T15:30:00Z") Instant expiresAt) {

    public static RegisterResponse from(RegistrationResult result) {
        return new RegisterResponse(result.user().userId(), result.user().phoneNumber().value(),
                result.user().fullName(), result.user().timeZone().getId(), result.user().status().name(),
                result.token().token(), result.token().expiresAt());
    }
}
