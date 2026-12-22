package com.platform.identity.api.dto;

import com.platform.identity.domain.User;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

@Schema(description = "The caller's own profile, including the provisioning status.")
public record UserResponse(
        @Schema(description = "User id (the JWT subject).", example = "3f2b8c1e-5d4a-4e7b-9c1a-0b6d2e8f4a71") UUID userId,
        @Schema(description = "International phone number.", example = "+972501234567") String phoneNumber,
        @Schema(description = "Full name.", example = "Dana Levi") String fullName,
        @Schema(description = "IANA time zone.", example = "Asia/Jerusalem") String timeZone,
        @Schema(description = "`PROVISIONING` until the wallet side confirms, then `ACTIVE`.", example = "ACTIVE") String status) {

    public static UserResponse from(User user) {
        return new UserResponse(user.userId(), user.phoneNumber().value(), user.fullName(), user.timeZone().getId(),
                user.status().name());
    }
}
