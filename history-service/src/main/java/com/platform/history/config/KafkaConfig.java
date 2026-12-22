package com.platform.history.config;

import com.platform.history.domain.exception.InvalidRequestException;
import com.platform.observability.KafkaContextInterceptor;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.kafka.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
public class KafkaConfig {

    /** Produced by wallet-service's outbox sweeper, keyed by owner wallet id. */
    public static final String LIFECYCLE_TOPIC = "transactions.lifecycle.events";
    public static final String LIFECYCLE_DLT_TOPIC = "transactions.lifecycle.events.dlt";

    /** Also declared by wallet-service (the producer); creating an existing topic is a no-op. */
    @Bean
    public NewTopic transactionLifecycleTopic() {
        return TopicBuilder.name(LIFECYCLE_TOPIC).partitions(6).replicas(1).build();
    }

    @Bean
    public NewTopic transactionLifecycleDeadLetterTopic() {
        return TopicBuilder.name(LIFECYCLE_DLT_TOPIC).partitions(6).replicas(1).build();
    }

    /**
     * Failed records (database errors) are retried with exponential backoff (3 retries, 500 ms doubling) and then
     * published to the dead-letter topic with the same key. An unreadable payload can never succeed, so it is
     * dead-lettered immediately.
     */
    @Bean
    public CommonErrorHandler historyErrorHandler(KafkaOperations<Object, Object> kafkaOperations) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaOperations,
                (record, exception) -> new TopicPartition(LIFECYCLE_DLT_TOPIC, -1));
        ExponentialBackOff backOff = new ExponentialBackOff(500L, 2.0);
        backOff.setMaxElapsedTime(3_500L);
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(InvalidRequestException.class);
        return handler;
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<Object, Object> kafkaListenerContainerFactory(
            ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
            ConsumerFactory<Object, Object> consumerFactory,
            KafkaContextInterceptor<Object, Object> kafkaContextInterceptor,
            CommonErrorHandler historyErrorHandler) {
        ConcurrentKafkaListenerContainerFactory<Object, Object> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        configurer.configure(factory, consumerFactory);
        factory.setRecordInterceptor(kafkaContextInterceptor);
        factory.setCommonErrorHandler(historyErrorHandler);
        return factory;
    }
}
