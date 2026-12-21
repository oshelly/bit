package com.platform.core.repository.redis;

import com.platform.core.domain.DailyLimit;
import com.platform.core.domain.LimitReservation;
import com.platform.core.domain.Money;
import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.ExternalDependencyException;
import com.platform.core.domain.port.DailyLimitStore;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Redis implementation of the daily limit. Every call goes through a circuit breaker and fails closed:
 * an unreachable Redis surfaces as {@code EXTERNAL_DEPENDENCY_UNAVAILABLE}, never as "limit not exceeded".
 */
@Component
public class RedisDailyLimitStore implements DailyLimitStore {

    private static final Logger LOGGER = LoggerFactory.getLogger(RedisDailyLimitStore.class);
    private static final int COMPENSATION_ATTEMPTS = 3;

    private final Clock clock;
    private final StringRedisTemplate redis;
    private final RedisScript<Long> commitScript;
    private final CircuitBreaker circuitBreaker;

    public RedisDailyLimitStore(Clock clock, StringRedisTemplate redis, RedisScript<Long> dailyLimitCommitScript,
                                CircuitBreakerRegistry circuitBreakers) {
        this.clock = clock;
        this.redis = redis;
        this.commitScript = dailyLimitCommitScript;
        this.circuitBreaker = circuitBreakers.circuitBreaker("redis-limit");
    }

    @Override
    public void checkWithinLimit(UUID walletId, ZoneId timeZone, Money amount) {
        String key = DailyLimit.keyFor(walletId, timeZone, clock.instant());
        LOGGER.debug("Limit gate read: zone={} key={}", timeZone, key);
        String value = guarded(() -> redis.opsForValue().get(key));
        long used = value == null ? 0L : Long.parseLong(value);
        if (used + DailyLimit.toUnits(amount) > DailyLimit.limitUnits()) {
            throw new BusinessRuleException(ErrorCode.DAILY_LIMIT_EXCEEDED);
        }
    }

    @Override
    public LimitReservation commit(UUID walletId, ZoneId timeZone, Money amount) {
        String key = DailyLimit.keyFor(walletId, timeZone, clock.instant());
        LOGGER.debug("Limit commit: zone={} key={}", timeZone, key);
        long units = DailyLimit.toUnits(amount);
        Long result = guarded(() -> redis.execute(commitScript, List.of(key), Long.toString(units),
                Long.toString(DailyLimit.limitUnits()), Long.toString(DailyLimit.TTL_SECONDS)));
        if (result == null) {
            throw ExternalDependencyException.unavailable();
        }
        if (result < 0) {
            throw new BusinessRuleException(ErrorCode.DAILY_LIMIT_EXCEEDED);
        }
        return new LimitReservation(key, units);
    }

    @Override
    public void compensate(LimitReservation reservation) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= COMPENSATION_ATTEMPTS; attempt++) {
            try {
                redis.opsForValue().decrement(reservation.key(), reservation.units());
                return;
            } catch (RuntimeException e) {
                last = e;
                LOGGER.warn("Daily limit compensation attempt {} failed", attempt);
            }
        }
        throw ExternalDependencyException.unavailable(last);
    }

    private <T> T guarded(Supplier<T> call) {
        try {
            return circuitBreaker.executeSupplier(call);
        } catch (RuntimeException e) {
            throw ExternalDependencyException.unavailable(e);
        }
    }
}
