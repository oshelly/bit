package com.platform.core.messaging;

import com.platform.core.api.AbstractTransferIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** The scheduler is switched on only here; the context is discarded so it cannot touch other tests' outbox rows. */
@TestPropertySource(properties = {"platform.outbox.sweeper.enabled=true", "platform.outbox.poll-interval=100ms"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OutboxSweeperScheduledIntegrationTest extends AbstractTransferIntegrationTest {

    @Test
    void scheduledSweeperPublishesNewEventsWithoutAnyManualTrigger() {
        UUID wallet = createWalletId(uniqueCustomer());
        String txId = deposit(wallet, "10", UUID.randomUUID().toString()).getBody().path("transactionId").asText();

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(jdbc.queryForObject("SELECT status FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND transaction_id = ?::uuid",
                        String.class, txId)).isEqualTo("PUBLISHED"));

        assertThat(TopicReader.awaitRecords("transactions.settlement", wallet.toString(), 1, Duration.ofSeconds(15)))
                .hasSize(1);
    }
}
