package com.platform.core.api.dto;

import com.platform.core.service.RegistrationResult;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "The created user, their wallet with the welcome credit, and an access token.")
public record RegisterResponse(
        @Schema(description = "Id of the new user.", example = "3f2b8c1e-5d4a-4e7b-9c1a-0b6d2e8f4a71") UUID userId,
        @Schema(description = "Normalized international phone number.", example = "+972501234567") String phoneNumber,
        @Schema(description = "Full name as stored.", example = "Dana Levi") String fullName,
        @Schema(description = "IANA time zone of the user and wallet.", example = "Asia/Jerusalem") String timeZone,
        @Schema(description = "Id of the user's only wallet.", example = "7a9d1c34-2b6e-4f08-8a53-c1e4d9b07f26") UUID walletId,
        @Schema(description = "Wallet currency. Always `ILS`.", example = "ILS") String currency,
        @Schema(description = "Wallet balance after the welcome credit (default 1000.0000).", example = "1000.0000") BigDecimal balance,
        @Schema(description = "Access token; use it in **Authorize** / `Authorization: Bearer`.",
                example = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIuLi4ifQ.signature") String token,
        @Schema(description = "Instant after which the token is rejected (UTC).", example = "2026-12-21T15:30:00Z") Instant expiresAt) {

    public static RegisterResponse from(RegistrationResult result) {
        return new RegisterResponse(result.user().userId(), result.user().phoneNumber().value(),
                result.user().fullName(), result.user().timeZone().getId(), result.wallet().walletId(),
                result.wallet().currency(), result.wallet().balance().amount(), result.token().token(),
                result.token().expiresAt());
    }
}
