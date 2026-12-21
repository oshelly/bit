package com.platform.core.api.dto;

import com.platform.core.service.RegistrationResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record RegisterResponse(UUID userId, String phoneNumber, String fullName, String timeZone, UUID walletId,
                               String currency, BigDecimal balance, String token, Instant expiresAt) {

    public static RegisterResponse from(RegistrationResult result) {
        return new RegisterResponse(result.user().userId(), result.user().phoneNumber().value(),
                result.user().fullName(), result.user().timeZone().getId(), result.wallet().walletId(),
                result.wallet().currency(), result.wallet().balance().amount(), result.token().token(),
                result.token().expiresAt());
    }
}
