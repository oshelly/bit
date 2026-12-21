package com.platform.core.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record LoginRequest(@NotBlank @Size(max = 32) String phoneNumber, @NotBlank @Size(max = 128) String password) {

    @Override
    public String toString() {
        return "LoginRequest[phoneNumber=<redacted>, password=<redacted>]";
    }
}
