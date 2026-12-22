package com.platform.identity.service;

import com.platform.identity.domain.port.UserStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/**
 * Last step of the user provisioning saga: {@code PROVISIONING -> ACTIVE} when the wallet side confirms. The guarded
 * {@code UPDATE ... WHERE status = 'PROVISIONING'} makes redelivery harmless: the first activation time is kept.
 */
@Service
public class UserProvisioningService {

    private static final Logger LOGGER = LoggerFactory.getLogger(UserProvisioningService.class);

    private final UserStore users;
    private final DomainMetrics metrics;
    private final Clock clock;

    public UserProvisioningService(UserStore users, DomainMetrics metrics, Clock clock) {
        this.users = users;
        this.metrics = metrics;
        this.clock = clock;
    }

    public ActivationOutcome markWalletProvisioned(UUID userId) {
        try (LogContext.Scope ignored = LogContext.withTags(Map.of(
                "flow", Flow.USER_PROVISIONING.name(), "step", "ACTIVATE", "user_id", String.valueOf(userId)))) {
            ActivationOutcome outcome;
            if (users.activateIfProvisioning(userId, clock.instant())) {
                outcome = ActivationOutcome.ACTIVATED;
            } else {
                outcome = users.findById(userId).isPresent()
                        ? ActivationOutcome.ALREADY_ACTIVE : ActivationOutcome.UNKNOWN_USER;
            }
            metrics.recordActivation(outcome);
            if (outcome == ActivationOutcome.UNKNOWN_USER) {
                LOGGER.warn("Wallet provisioned for an unknown user {}; ignoring", userId);
            } else {
                LOGGER.info("Wallet provisioned event for user {} handled: {}", userId, outcome);
            }
            return outcome;
        }
    }
}
