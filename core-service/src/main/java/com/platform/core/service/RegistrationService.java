package com.platform.core.service;

import com.platform.core.domain.IssuedToken;
import com.platform.core.domain.PasswordPolicy;
import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.RegistrationSettings;
import com.platform.core.domain.User;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.port.PasswordHasher;
import com.platform.core.domain.port.TokenIssuer;
import com.platform.core.domain.port.UserStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.ZoneId;
import java.util.Map;

/**
 * Registration: user, wallet and the onboarding credit commit together or not at all. The BCrypt hash is computed
 * before the transaction opens so a slow hash never holds a connection. The credit is an ordinary deposit from a
 * SYSTEM_FUNDING shard (double-entry, outbox event) keyed {@code registration-credit:<userId>}.
 */
@Service
public class RegistrationService {

    private static final Logger LOGGER = LoggerFactory.getLogger(RegistrationService.class);

    private final UserStore users;
    private final WalletService wallets;
    private final DepositService deposits;
    private final PasswordHasher hasher;
    private final TokenIssuer tokens;
    private final RegistrationSettings settings;
    private final TransactionTemplate transactionTemplate;
    private final DomainMetrics metrics;

    public RegistrationService(UserStore users, WalletService wallets, DepositService deposits, PasswordHasher hasher,
                               TokenIssuer tokens, RegistrationSettings settings, TransactionTemplate transactionTemplate,
                               DomainMetrics metrics) {
        this.users = users;
        this.wallets = wallets;
        this.deposits = deposits;
        this.hasher = hasher;
        this.tokens = tokens;
        this.settings = settings;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
    }

    public RegistrationResult register(String rawPhone, String fullName, String password, String rawTimeZone) {
        try (LogContext.Scope ignored = LogContext.withTags(Map.of(
                "flow", Flow.USER_REGISTRATION.name(), "step", "REGISTER"))) {
            PhoneNumber phone = PhoneNumber.of(rawPhone);
            String name = User.requireFullName(fullName);
            PasswordPolicy.validate(password);
            ZoneId zone = Wallet.parseTimeZone(rawTimeZone);
            LOGGER.debug("Registration requested: phone={} timeZone={}", phone.masked(), zone);

            User user = User.newUser(phone, name, hasher.hash(password), zone);
            Wallet wallet = transactionTemplate.execute(status -> persist(user));

            IssuedToken token = tokens.issue(user.userId());
            metrics.recordAuth(AuthOperation.REGISTER, AuthOutcome.SUCCESS);
            LOGGER.info("User registered: user={} wallet={}", user.userId(), wallet.walletId());
            return new RegistrationResult(user, wallet, token);
        } catch (RuntimeException e) {
            metrics.recordAuth(AuthOperation.REGISTER, DomainMetrics.authOutcomeOf(e));
            throw e;
        }
    }

    private Wallet persist(User user) {
        if (!users.insertIfAbsent(user)) {
            LOGGER.debug("Registration rejected: phone {} is already registered", user.phoneNumber().masked());
            throw new ConflictException(ErrorCode.PHONE_ALREADY_REGISTERED);
        }
        Wallet wallet = wallets.createWalletForUser(user.userId(), user.timeZone());
        if (settings.hasInitialCredit()) {
            String key = "registration-credit:" + user.userId();
            deposits.deposit(wallet.walletId(), settings.initialBalance(), key);
            wallet = wallets.walletOf(user.userId());
            LOGGER.debug("Initial credit applied: wallet={} balance={}", wallet.walletId(),
                    wallet.balance().amount().toPlainString());
        }
        return wallet;
    }

}
