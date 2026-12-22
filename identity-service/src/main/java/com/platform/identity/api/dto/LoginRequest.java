package com.platform.identity.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Login credentials.")
public record LoginRequest(
        @Schema(description = "Registered phone number, in international (`+9725XXXXXXXX`) or local (`05XXXXXXXX`) format.",
                example = "+972501234567", maxLength = 32, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Size(max = 32) String phoneNumber,
        @Schema(description = "The password chosen at registration.", example = "Sup3r-Secret-pw", format = "password",
                maxLength = 128, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Size(max = 128) String password) {

    @Override
    public String toString() {
        return "LoginRequest[phoneNumber=<redacted>, password=<redacted>]";
    }
}
