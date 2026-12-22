package com.platform.core.service;

import com.platform.core.AbstractIntegrationTest;
import com.platform.core.OutboxFixture;
import com.platform.core.domain.ClaimedOutboxEvent;
import com.platform.core.domain.OutboxStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {"platform.outbox.batch-size=5", "platform.outbox.sweeper.enabled=false"})
class OutboxServiceIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private OutboxService outbox;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void isolate() {
        OutboxFixture.neutralizeExistingPendingEvents(jdbc);
    }

    private UUID event(long ageSeconds) {
        return OutboxFixture.insertEvent(jdbc, Instant.now().minusSeconds(ageSeconds));
    }

    private Set<UUID> ids(List<ClaimedOutboxEvent> claimed) {
        return claimed.stream().map(ClaimedOutboxEvent::eventId).collect(Collectors.toSet());
    }

    private String status(UUID id) {
        return jdbc.queryForObject("SELECT status FROM wallet.outbox_events WHERE event_id = ?", String.class, id);
    }

    private int retryCount(UUID id) {
        return jdbc.queryForObject("SELECT retry_count FROM wallet.outbox_events WHERE event_id = ?", Integer.class, id);
    }

    @Test
    void claimReturnsTheOldestEventsFirstUpToTheBatchSizeAndLeasesThem() {
        List<UUID> inOrder = new ArrayList<>();
        for (int age = 70; age > 60; age--) {
            inOrder.add(event(age));
        }

        List<ClaimedOutboxEvent> claimed = outbox.claimBatch();

        assertThat(claimed).hasSize(5);
        assertThat(claimed.stream().map(ClaimedOutboxEvent::eventId).toList()).isEqualTo(inOrder.subList(0, 5));
        ClaimedOutboxEvent first = claimed.get(0);
        assertThat(first.eventType()).isEqualTo("DEPOSIT_CREATED");
        assertThat(first.tid()).isEqualTo("tid-" + first.eventId());
        assertThat(first.retryCount()).isZero();
        for (UUID id : ids(claimed)) {
            assertThat(status(id)).isEqualTo("PENDING");
            assertThat(OutboxFixture.secondsUntilUnlocked(jdbc, id)).isBetween(new BigDecimal("25"), new BigDecimal("31"));
        }
    }

    @Test
    void leasedEventsAreNotClaimedAgainWhileTheLeaseIsActive() {
        for (int i = 0; i < 5; i++) {
            event(10);
        }
        assertThat(outbox.claimBatch()).hasSize(5);

        assertThat(outbox.claimBatch()).isEmpty();
    }

    @Test
    void concurrentClaimersNeverReceiveTheSameEvent() throws Exception {
        Set<UUID> created = new HashSet<>();
        for (int i = 0; i < 40; i++) {
            created.add(event(100 - i));
        }
        int claimers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(claimers);
        CountDownLatch ready = new CountDownLatch(claimers);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<List<ClaimedOutboxEvent>>> futures = new ArrayList<>();
        for (int i = 0; i < claimers; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return outbox.claimBatch();
            }));
        }
        ready.await();
        go.countDown();

        List<UUID> all = new ArrayList<>();
        for (Future<List<ClaimedOutboxEvent>> future : futures) {
            future.get().forEach(e -> all.add(e.eventId()));
        }
        pool.shutdown();

        assertThat(all).hasSize(40).doesNotHaveDuplicates();
        assertThat(new HashSet<>(all)).isEqualTo(created);
    }

    @Test
    void expiredLeaseIsReclaimedAfterACrash() {
        UUID id = event(10);
        assertThat(ids(outbox.claimBatch())).contains(id);
        assertThat(outbox.claimBatch()).isEmpty();

        jdbc.update("UPDATE wallet.outbox_events SET locked_until = NOW() - INTERVAL '1 second' WHERE event_id = ?", id);

        assertThat(ids(outbox.claimBatch())).containsExactly(id);
    }

    @Test
    void markPublishedFinishesTheEventAndReleasesTheLease() {
        UUID id = event(10);
        outbox.claimBatch();

        assertThat(outbox.markPublished(id)).isTrue();

        assertThat(status(id)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject("SELECT published_at IS NOT NULL AND locked_until IS NULL FROM wallet.outbox_events "
                + "WHERE event_id = ?", Boolean.class, id)).isTrue();
        jdbc.update("UPDATE wallet.outbox_events SET created_at = NOW() - INTERVAL '1 hour' WHERE event_id = ?", id);
        assertThat(outbox.claimBatch()).isEmpty();
        assertThat(outbox.markPublished(id)).isFalse();
    }

    @Test
    void failureSchedulesExponentialBackoffAndHidesTheEventUntilItExpires() {
        UUID id = event(10);
        outbox.claimBatch();

        assertThat(outbox.recordFailure(id)).isEqualTo(OutboxStatus.PENDING);
        assertThat(retryCount(id)).isEqualTo(1);
        assertThat(OutboxFixture.secondsUntilUnlocked(jdbc, id)).isBetween(new BigDecimal("0.2"), new BigDecimal("1.05"));
        assertThat(outbox.claimBatch()).isEmpty();

        assertThat(outbox.recordFailure(id)).isEqualTo(OutboxStatus.PENDING);
        assertThat(retryCount(id)).isEqualTo(2);
        assertThat(OutboxFixture.secondsUntilUnlocked(jdbc, id)).isBetween(new BigDecimal("1.2"), new BigDecimal("2.05"));

        assertThat(outbox.recordFailure(id)).isEqualTo(OutboxStatus.PENDING);
        assertThat(OutboxFixture.secondsUntilUnlocked(jdbc, id)).isBetween(new BigDecimal("3.2"), new BigDecimal("4.05"));
    }

    @Test
    void eventBecomesDeadAfterTheMaximumNumberOfRetries() {
        UUID id = event(10);
        jdbc.update("UPDATE wallet.outbox_events SET retry_count = 9 WHERE event_id = ?", id);

        assertThat(outbox.recordFailure(id)).isEqualTo(OutboxStatus.DEAD);

        assertThat(status(id)).isEqualTo("DEAD");
        assertThat(retryCount(id)).isEqualTo(10);
        jdbc.update("UPDATE wallet.outbox_events SET locked_until = NULL WHERE event_id = ?", id);
        assertThat(outbox.claimBatch()).isEmpty();
        assertThat(outbox.markPublished(id)).isFalse();
    }

    @Test
    void failureOfAnAlreadyFinishedEventDoesNothing() {
        UUID id = event(10);
        outbox.claimBatch();
        outbox.markPublished(id);

        assertThat(outbox.recordFailure(id)).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(retryCount(id)).isZero();
    }
}
