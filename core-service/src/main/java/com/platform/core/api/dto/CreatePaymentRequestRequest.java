package com.platform.core.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/** The requester is never part of the body: it is the authenticated JWT user. */
@Schema(description = "Ask another user (the payer) for money. The requester is always the authenticated user.")
public record CreatePaymentRequestRequest(
        @Schema(description = "Phone number of the user who should pay, international (`+9725XXXXXXXX`) or local (`05XXXXXXXX`). "
                + "Must belong to a registered user other than you.",
                example = "+972521234567", maxLength = 32, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Size(max = 32) String payerPhoneNumber,
        @Schema(description = "Amount requested: greater than 0, at most 4 decimal places.",
                example = "40.00", type = "number", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull BigDecimal amount,
        @Schema(description = "Currency code. Optional; only `ILS` is supported (default).", example = "ILS",
                allowableValues = "ILS", maxLength = 3, requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        @Size(max = 3) String currency,
        @Schema(description = "Optional message shown with the request.", example = "Dinner on Friday", maxLength = 255,
                requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        @Size(max = 255) String note) {
}
