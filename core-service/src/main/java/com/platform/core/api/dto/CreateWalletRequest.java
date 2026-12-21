package com.platform.core.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** {@code timeZone} is an optional IANA zone id (defaults to Asia/Jerusalem) that fixes the daily limit's calendar day. */
public record CreateWalletRequest(@NotBlank @Size(max = 64) String customerId, String currency, String timeZone) {
}
