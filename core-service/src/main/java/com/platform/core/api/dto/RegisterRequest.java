package com.platform.core.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** {@code timeZone} is optional (IANA id, default Asia/Jerusalem). The password never appears in {@link #toString()}. */
public record RegisterRequest(@NotBlank @Size(max = 32) String phoneNumber, @NotBlank @Size(max = 120) String fullName,
                              @NotBlank @Size(max = 128) String password, @Size(max = 64) String timeZone) {

    @Override
    public String toString() {
        return "RegisterRequest[phoneNumber=<redacted>, fullName=<redacted>, password=<redacted>, timeZone=" + timeZone + "]";
    }
}
