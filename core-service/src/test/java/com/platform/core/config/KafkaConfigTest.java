package com.platform.core.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class KafkaConfigTest {

    @Test
    void failedUserEventsAreDeadLetteredOnTheirOwnTopic() {
        assertThat(KafkaConfig.deadLetterTopicOf("identity.users.events")).isEqualTo("identity.users.events.dlt");
    }

    @Test
    void everythingElseUsesTheSettlementDeadLetterTopic() {
        assertThat(KafkaConfig.deadLetterTopicOf("transactions.settlement")).isEqualTo("transactions.settlement.dlt");
    }

    @Test
    void topicNamesMatchTheContractWithIdentityService() {
        assertThat(KafkaConfig.USER_EVENTS_TOPIC).isEqualTo("identity.users.events");
        assertThat(KafkaConfig.WALLET_LIFECYCLE_TOPIC).isEqualTo("wallet.lifecycle.events");
    }
}
