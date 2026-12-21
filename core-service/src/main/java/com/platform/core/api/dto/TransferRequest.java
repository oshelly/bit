package com.platform.core.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * P2P transfer request. The sender is never part of the body: it is the authenticated JWT user.
 * {@code currency} is optional and defaults to {@code ILS}.
 */
@Schema(description = "Transfer to another user. The sender is always the authenticated user and cannot be chosen in the body.")
public record TransferRequest(
        @Schema(description = "Phone number of the recipient, international (`+9725XXXXXXXX`) or local (`05XXXXXXXX`). "
                + "Must belong to a registered user other than you.",
                example = "+972521234567", maxLength = 32, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Size(max = 32) String recipientPhoneNumber,
        @Schema(description = "Amount to send: greater than 0, at most 4 decimal places.",
                example = "25.50", type = "number", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull BigDecimal amount,
        @Schema(description = "Currency code. Optional; only `ILS` is supported (default).", example = "ILS",
                allowableValues = "ILS", maxLength = 3, requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        @Size(max = 3) String currency) {
}
