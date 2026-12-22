package com.platform.identity.service;

import com.platform.identity.domain.IssuedToken;
import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.exception.UnauthorizedException;
import com.platform.identity.domain.port.PasswordHasher;
import com.platform.identity.domain.port.TokenIssuer;
import com.platform.identity.domain.port.UserStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;

/**
 * Login. An unknown phone number and a wrong password are indistinguishable: same exception, same message, and the same
 * hashing work (a dummy BCrypt match runs when the account does not exist).
 */
@Service
public class AuthService {

    private static final Logger LOGGER = LoggerFactory.getLogger(AuthService.class);

    private final UserStore users;
    private final PasswordHasher hasher;
    private final TokenIssuer tokens;
    private final DomainMetrics metrics;

    public AuthService(UserStore users, PasswordHasher hasher, TokenIssuer tokens, DomainMetrics metrics) {
        this.users = users;
        this.hasher = hasher;
        this.tokens = tokens;
        this.metrics = metrics;
    }

    public LoginResult login(String rawPhone, String password) {
        try (LogContext.Scope ignored = LogContext.withTags(Map.of("flow", "AUTH", "step", "LOGIN"))) {
            PhoneNumber phone = PhoneNumber.of(rawPhone);
            LOGGER.debug("Login attempt for {}", phone.masked());
            Optional<User> found = users.findByPhone(phone);
            if (found.isEmpty()) {
                hasher.matchesAgainstDummy(password);
                LOGGER.debug("Login rejected: no account for {}", phone.masked());
                throw new UnauthorizedException();
            }
            User user = found.get();
            if (!hasher.matches(password, user.passwordHash())) {
                LOGGER.debug("Login rejected: password mismatch for user {}", user.userId());
                throw new UnauthorizedException();
            }
            IssuedToken token = tokens.issue(user.userId());
            metrics.recordAuth(AuthOperation.LOGIN, AuthOutcome.SUCCESS);
            LOGGER.info("Login succeeded for user {}", user.userId());
            return new LoginResult(user, token);
        } catch (RuntimeException e) {
            metrics.recordAuth(AuthOperation.LOGIN, DomainMetrics.authOutcomeOf(e));
            throw e;
        }
    }
}
