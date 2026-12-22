package com.platform.identity.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.identity.domain.IssuedToken;
import com.platform.identity.domain.OutboxEvent;
import com.platform.identity.domain.PasswordPolicy;
import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.UserRegisteredEvent;
import com.platform.identity.domain.exception.ConflictException;
import com.platform.identity.domain.exception.ErrorCode;
import com.platform.identity.domain.exception.ExternalDependencyException;
import com.platform.identity.domain.port.OutboxStore;
import com.platform.identity.domain.port.PasswordHasher;
import com.platform.identity.domain.port.TokenIssuer;
import com.platform.identity.domain.port.UserStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

/**
 * First step of the user provisioning saga. The user (status {@code PROVISIONING}) and the {@code USER_REGISTERED}
 * outbox event commit together or not at all; the wallet side reacts to the event and the user becomes {@code ACTIVE}
 * when {@code WalletProvisionedEvent} comes back ({@link UserProvisioningService}). The BCrypt hash is computed before
 * the transaction opens so a slow hash never holds a connection; the token is issued after the commit.
 */
@Service
public class RegistrationService {

    private static final Logger LOGGER = LoggerFactory.getLogger(RegistrationService.class);

    private final UserStore users;
    private final OutboxStore outbox;
    private final PasswordHasher hasher;
    private final TokenIssuer tokens;
    private final TransactionTemplate transactionTemplate;
    private final DomainMetrics metrics;
    private final ObjectMapper json;

    public RegistrationService(UserStore users, OutboxStore outbox, PasswordHasher hasher, TokenIssuer tokens,
                               TransactionTemplate transactionTemplate, DomainMetrics metrics, ObjectMapper json) {
        this.users = users;
        this.outbox = outbox;
        this.hasher = hasher;
        this.tokens = tokens;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
        this.json = json;
    }

    public RegistrationResult register(String rawPhone, String fullName, String password, String rawTimeZone) {
        try (LogContext.Scope ignored = LogContext.withTags(Map.of(
                "flow", Flow.USER_REGISTRATION.name(), "step", "REGISTER"))) {
            PhoneNumber phone = PhoneNumber.of(rawPhone);
            String name = User.requireFullName(fullName);
            PasswordPolicy.validate(password);
            ZoneId zone = User.parseTimeZone(rawTimeZone);
            LOGGER.debug("Registration requested: phone={} timeZone={}", phone.masked(), zone);

            User user = User.newUser(phone, name, hasher.hash(password), zone);
            transactionTemplate.execute(status -> persist(user));

            IssuedToken token = tokens.issue(user.userId());
            metrics.recordAuth(AuthOperation.REGISTER, AuthOutcome.SUCCESS);
            LOGGER.info("User registered with status {}: user={}", user.status(), user.userId());
            return new RegistrationResult(user, token);
        } catch (RuntimeException e) {
            metrics.recordAuth(AuthOperation.REGISTER, DomainMetrics.authOutcomeOf(e));
            throw e;
        }
    }

    private User persist(User user) {
        if (!users.insertIfAbsent(user)) {
            LOGGER.debug("Registration rejected: phone {} is already registered", user.phoneNumber().masked());
            throw new ConflictException(ErrorCode.PHONE_ALREADY_REGISTERED);
        }
        OutboxEvent event = new OutboxEvent(UUID.randomUUID(), user.userId(), OutboxEvent.USER_REGISTERED,
                payloadOf(user), LogContext.getTid());
        outbox.append(event);
        LOGGER.debug("User {} saved as PROVISIONING with outbox event {}", user.userId(), event.eventId());
        return user;
    }

    private String payloadOf(User user) {
        try {
            return json.writeValueAsString(UserRegisteredEvent.of(user));
        } catch (JsonProcessingException e) {
            throw new ExternalDependencyException(e);
        }
    }
}
