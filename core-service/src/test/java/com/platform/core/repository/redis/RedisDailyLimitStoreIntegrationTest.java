package com.platform.core.repository.redis;

import com.platform.core.AbstractIntegrationTest;
import com.platform.core.domain.DailyLimit;
import com.platform.core.domain.LimitReservation;
import com.platform.core.domain.Money;
import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RedisDailyLimitStoreIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private RedisScript<Long> dailyLimitCommitScript;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    private static final ZoneId ZONE = DailyLimit.DEFAULT_ZONE;

    private MutableClock clock;
    private RedisDailyLimitStore store;
    private UUID wallet;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-06-10T09:00:00Z"));
        store = new RedisDailyLimitStore(clock, redis, dailyLimitCommitScript, circuitBreakers);
        wallet = UUID.randomUUID();
    }

    private long used(String key) {
        String value = redis.opsForValue().get(key);
        return value == null ? 0L : Long.parseLong(value);
    }

    private void assertLimitExceeded(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOf(BusinessRuleException.class)
                .extracting(e -> ((BusinessRuleException) e).errorCode()).isEqualTo(ErrorCode.DAILY_LIMIT_EXCEEDED);
    }

    @Test
    void commitAcceptsUpToExactlyTheLimitAndRejectsOneUnitMore() {
        LimitReservation first = store.commit(wallet, ZONE, Money.ils("3000"));
        store.commit(wallet, ZONE, Money.ils("2000"));

        assertThat(used(first.key())).isEqualTo(50_000_000L);
        assertLimitExceeded(() -> store.commit(wallet, ZONE, Money.ils("0.0001")));
        assertThat(used(first.key())).isEqualTo(50_000_000L);
    }

    @Test
    void commitRejectsASingleAmountAboveTheLimitWithoutTouchingTheCounter() {
        assertLimitExceeded(() -> store.commit(wallet, ZONE, Money.ils("5000.0001")));

        assertThat(redis.hasKey(DailyLimit.keyFor(wallet, ZONE, clock.instant()))).isFalse();
    }

    @Test
    void firstWriteSetsTwentyFiveHourTtlAndLaterWritesDoNotExtendIt() throws Exception {
        LimitReservation first = store.commit(wallet, ZONE, Money.ils("10"));
        Long ttlAfterFirst = redis.getExpire(first.key(), TimeUnit.SECONDS);
        assertThat(ttlAfterFirst).isBetween(DailyLimit.TTL_SECONDS - 5, DailyLimit.TTL_SECONDS);

        redis.expire(first.key(), java.time.Duration.ofSeconds(1000));
        store.commit(wallet, ZONE, Money.ils("10"));

        assertThat(redis.getExpire(first.key(), TimeUnit.SECONDS)).isBetween(990L, 1000L);
    }

    @Test
    void checkWithinLimitIsReadOnly() {
        store.checkWithinLimit(wallet, ZONE, Money.ils("5000"));

        assertThat(redis.hasKey(DailyLimit.keyFor(wallet, ZONE, clock.instant()))).isFalse();

        store.commit(wallet, ZONE, Money.ils("4000"));
        store.checkWithinLimit(wallet, ZONE, Money.ils("1000"));
        assertLimitExceeded(() -> store.checkWithinLimit(wallet, ZONE, Money.ils("1000.0001")));
        assertThat(used(DailyLimit.keyFor(wallet, ZONE, clock.instant()))).isEqualTo(40_000_000L);
    }

    @Test
    void compensateRestoresTheCounter() {
        store.commit(wallet, ZONE, Money.ils("100"));
        LimitReservation second = store.commit(wallet, ZONE, Money.ils("250"));

        store.compensate(second);

        assertThat(used(second.key())).isEqualTo(1_000_000L);
    }

    @Test
    void compensateUsesTheReservationKeyEvenAfterTheDayRolledOver() {
        LimitReservation reservation = store.commit(wallet, ZONE, Money.ils("100"));
        clock.set(Instant.parse("2026-06-10T21:30:00Z")); // 00:30 next day in Asia/Jerusalem

        store.compensate(reservation);

        assertThat(used(reservation.key())).isZero();
        assertThat(redis.hasKey(DailyLimit.keyFor(wallet, ZONE, clock.instant()))).isFalse();
    }

    @Test
    void eachJerusalemCalendarDayHasItsOwnCounter() {
        store.commit(wallet, ZONE, Money.ils("5000"));
        assertLimitExceeded(() -> store.commit(wallet, ZONE, Money.ils("1")));

        clock.set(Instant.parse("2026-06-10T21:00:00Z")); // exactly local midnight

        LimitReservation nextDay = store.commit(wallet, ZONE, Money.ils("5000"));
        assertThat(nextDay.key()).endsWith(":20260611");
        assertThat(used(nextDay.key())).isEqualTo(50_000_000L);
    }

    @Test
    void sameInstantUsesSeparateCountersPerWalletZone() {
        // 2026-06-10T09:00Z is June 10th in Jerusalem, in New York, and in Kiritimati (UTC+14, 23:00 local).
        // Move to 22:30Z: it is already June 11th in Jerusalem (01:30) but still June 10th in New York (18:30).
        clock.set(Instant.parse("2026-06-10T22:30:00Z"));
        ZoneId jerusalem = ZoneId.of("Asia/Jerusalem");
        ZoneId newYork = ZoneId.of("America/New_York");

        LimitReservation jerusalemReservation = store.commit(wallet, jerusalem, Money.ils("5000"));
        LimitReservation newYorkReservation = store.commit(wallet, newYork, Money.ils("5000"));

        assertThat(jerusalemReservation.key()).endsWith(":20260611");
        assertThat(newYorkReservation.key()).endsWith(":20260610");
        assertThat(used(jerusalemReservation.key())).isEqualTo(50_000_000L);
        assertThat(used(newYorkReservation.key())).isEqualTo(50_000_000L);
    }

    @Test
    void limitResetsAtLocalMidnightOfTheWalletZoneNotJerusalem() {
        ZoneId newYork = ZoneId.of("America/New_York");
        clock.set(Instant.parse("2026-06-10T20:00:00Z")); // 16:00 in New York, June 10th
        store.commit(wallet, newYork, Money.ils("5000"));
        assertLimitExceeded(() -> store.commit(wallet, newYork, Money.ils("1")));

        // 21:30Z is past Jerusalem midnight but still June 10th in New York: the limit must still hold.
        clock.set(Instant.parse("2026-06-10T21:30:00Z"));
        assertLimitExceeded(() -> store.commit(wallet, newYork, Money.ils("1")));
        assertLimitExceeded(() -> store.checkWithinLimit(wallet, newYork, Money.ils("1")));

        // 04:00Z on June 11th is exactly New York local midnight (UTC-4 in summer).
        clock.set(Instant.parse("2026-06-11T04:00:00Z"));
        LimitReservation nextDay = store.commit(wallet, newYork, Money.ils("5000"));
        assertThat(nextDay.key()).endsWith(":20260611");
    }

    @Test
    void concurrentCommitsNeverExceedTheLimit() throws Exception {
        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                try {
                    store.commit(wallet, ZONE, Money.ils("200"));
                    return true;
                } catch (BusinessRuleException e) {
                    return false;
                }
            }));
        }
        ready.await();
        go.countDown();
        int accepted = 0;
        for (Future<Boolean> future : futures) {
            if (future.get()) {
                accepted++;
            }
        }
        pool.shutdown();

        assertThat(accepted).isEqualTo(25);
        assertThat(used(DailyLimit.keyFor(wallet, ZONE, clock.instant()))).isEqualTo(50_000_000L);
    }

    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void set(Instant instant) {
            this.now = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
