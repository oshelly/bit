package com.platform.identity.service;

import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.UserStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UserProvisioningServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final FakeUserStore users = new FakeUserStore();
    private UserProvisioningService service;
    private User user;

    @BeforeEach
    void setUp() {
        user = User.newUser(PhoneNumber.of("+972501234567"), "Dana Levi", "hash", ZoneId.of("Asia/Jerusalem"));
        users.insertIfAbsent(user);
        service = new UserProvisioningService(users, new DomainMetrics(registry), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private double count(String outcome) {
        return registry.get("identity.users.activated.total").tag("outcome", outcome).counter().count();
    }

    @Test
    void walletProvisionedMovesProvisioningToActive() {
        ActivationOutcome outcome = service.markWalletProvisioned(user.userId());

        assertThat(outcome).isEqualTo(ActivationOutcome.ACTIVATED);
        User stored = users.users.get(user.userId());
        assertThat(stored.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(stored.activatedAt()).isEqualTo(NOW);
        assertThat(count("ACTIVATED")).isEqualTo(1.0);
    }

    @Test
    void aRedeliveredEventIsANoOpAndKeepsTheFirstActivationTime() {
        service.markWalletProvisioned(user.userId());
        Instant first = users.users.get(user.userId()).activatedAt();
        service = new UserProvisioningService(users, new DomainMetrics(registry),
                Clock.fixed(NOW.plusSeconds(60), ZoneOffset.UTC));

        ActivationOutcome again = service.markWalletProvisioned(user.userId());

        assertThat(again).isEqualTo(ActivationOutcome.ALREADY_ACTIVE);
        assertThat(users.users.get(user.userId()).activatedAt()).isEqualTo(first);
        assertThat(count("ALREADY_ACTIVE")).isEqualTo(1.0);
    }

    @Test
    void anUnknownUserIsReportedAndChangesNothing() {
        ActivationOutcome outcome = service.markWalletProvisioned(UUID.randomUUID());

        assertThat(outcome).isEqualTo(ActivationOutcome.UNKNOWN_USER);
        assertThat(users.users).hasSize(1);
        assertThat(users.users.get(user.userId()).status()).isEqualTo(UserStatus.PROVISIONING);
        assertThat(count("UNKNOWN_USER")).isEqualTo(1.0);
    }
}
