package com.platform.core.config;

import com.platform.observability.KafkaContextInterceptor;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.kafka.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
public class KafkaConfig {

    public static final String SETTLEMENT_TOPIC = "transactions.settlement";
    public static final String SETTLEMENT_DLT_TOPIC = "transactions.settlement.dlt";
    public static final String USER_EVENTS_TOPIC = "identity.users.events";
    public static final String USER_EVENTS_DLT_TOPIC = "identity.users.events.dlt";
    public static final String WALLET_LIFECYCLE_TOPIC = "wallet.lifecycle.events";
    public static final String TRANSACTION_LIFECYCLE_TOPIC = "transactions.lifecycle.events";

    @Bean
    public org.apache.kafka.clients.admin.NewTopic settlementTopic() {
        return org.springframework.kafka.config.TopicBuilder.name(SETTLEMENT_TOPIC).partitions(6).replicas(1).build();
    }

    @Bean
    public org.apache.kafka.clients.admin.NewTopic settlementDeadLetterTopic() {
        return org.springframework.kafka.config.TopicBuilder.name(SETTLEMENT_DLT_TOPIC).partitions(6).replicas(1).build();
    }

    /** Also declared by identity-service (the producer); creating an existing topic is a no-op. */
    @Bean
    public org.apache.kafka.clients.admin.NewTopic userEventsTopic() {
        return org.springframework.kafka.config.TopicBuilder.name(USER_EVENTS_TOPIC).partitions(6).replicas(1).build();
    }

    @Bean
    public org.apache.kafka.clients.admin.NewTopic userEventsDeadLetterTopic() {
        return org.springframework.kafka.config.TopicBuilder.name(USER_EVENTS_DLT_TOPIC).partitions(6).replicas(1).build();
    }

    /** Wallet lifecycle events (WALLET_PROVISIONED) are published here by the outbox sweeper. */
    @Bean
    public org.apache.kafka.clients.admin.NewTopic walletLifecycleTopic() {
        return org.springframework.kafka.config.TopicBuilder.name(WALLET_LIFECYCLE_TOPIC).partitions(6).replicas(1).build();
    }

    /** History read-model events, keyed by owner wallet id; consumed (and dead-lettered) by history-service. */
    @Bean
    public org.apache.kafka.clients.admin.NewTopic transactionLifecycleTopic() {
        return org.springframework.kafka.config.TopicBuilder.name(TRANSACTION_LIFECYCLE_TOPIC).partitions(6).replicas(1).build();
    }

    /** A failed user event is dead-lettered on its own topic; everything else uses the settlement dead-letter topic. */
    static String deadLetterTopicOf(String sourceTopic) {
        return USER_EVENTS_TOPIC.equals(sourceTopic) ? USER_EVENTS_DLT_TOPIC : SETTLEMENT_DLT_TOPIC;
    }

    /**
     * Failed records (unknown transaction, unreadable payload, database errors) are retried with exponential backoff
     * (3 retries, 500 ms doubling) and then published to the dead-letter topic with the same key.
     */
    @Bean
    public CommonErrorHandler settlementErrorHandler(KafkaOperations<Object, Object> kafkaOperations) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaOperations,
                (record, exception) -> new TopicPartition(deadLetterTopicOf(record.topic()), -1));
        ExponentialBackOff backOff = new ExponentialBackOff(500L, 2.0);
        backOff.setMaxElapsedTime(3_500L);
        return new DefaultErrorHandler(recoverer, backOff);
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<Object, Object> kafkaListenerContainerFactory(
            ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
            ConsumerFactory<Object, Object> consumerFactory,
            KafkaContextInterceptor<Object, Object> kafkaContextInterceptor,
            CommonErrorHandler settlementErrorHandler) {
        ConcurrentKafkaListenerContainerFactory<Object, Object> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        configurer.configure(factory, consumerFactory);
        factory.setRecordInterceptor(kafkaContextInterceptor);
        factory.setCommonErrorHandler(settlementErrorHandler);
        return factory;
    }
}
