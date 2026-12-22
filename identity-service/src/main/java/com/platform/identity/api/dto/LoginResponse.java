package com.platform.identity.api.dto;

import com.platform.identity.service.LoginResult;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "A fresh access token.")
public record LoginResponse(
        @Schema(description = "JWT (HS256). Send it as `Authorization: Bearer <token>`. In Swagger UI paste it into **Authorize**.",
                example = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIuLi4ifQ.signature")
        String token,
        @Schema(description = "Instant after which the token is rejected (UTC).", example = "2026-12-21T15:30:00Z")
        Instant expiresAt) {

    public static LoginResponse from(LoginResult result) {
        return new LoginResponse(result.token().token(), result.token().expiresAt());
    }
}
