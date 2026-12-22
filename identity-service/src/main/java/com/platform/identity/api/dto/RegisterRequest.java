package com.platform.identity.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** {@code timeZone} is optional (IANA id, default Asia/Jerusalem). The password never appears in {@link #toString()}. */
@Schema(description = "Registration data. The user is saved as `PROVISIONING` together with a `UserRegisteredEvent` in a single transaction.")
public record RegisterRequest(
        @Schema(description = "Phone number, the login identifier. International E.164 (`+9725XXXXXXXX`) or local Israeli (`05XXXXXXXX`, "
                + "stored as `+9725XXXXXXXX`). Separators such as spaces and dashes are ignored.",
                example = "+972501234567", maxLength = 32, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Size(max = 32) String phoneNumber,
        @Schema(description = "Full display name shown to other users who find you by phone.",
                example = "Dana Levi", maxLength = 120, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Size(max = 120) String fullName,
        @Schema(description = "Password, 8 to 72 bytes (UTF-8). Stored only as a BCrypt hash.",
                example = "Sup3r-Secret-pw", format = "password", minLength = 8, maxLength = 128,
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Size(max = 128) String password,
        @Schema(description = "User IANA time zone id. Defaults to `Asia/Jerusalem`. Cannot be changed later.",
                example = "Asia/Jerusalem", maxLength = 64, requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        @Size(max = 64) String timeZone) {

    @Override
    public String toString() {
        return "RegisterRequest[phoneNumber=<redacted>, fullName=<redacted>, password=<redacted>, timeZone=" + timeZone + "]";
    }
}
