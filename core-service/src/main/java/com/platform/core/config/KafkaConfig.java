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

    @Bean
    public org.apache.kafka.clients.admin.NewTopic settlementTopic() {
        return org.springframework.kafka.config.TopicBuilder.name(SETTLEMENT_TOPIC).partitions(6).replicas(1).build();
    }

    @Bean
    public org.apache.kafka.clients.admin.NewTopic settlementDeadLetterTopic() {
        return org.springframework.kafka.config.TopicBuilder.name(SETTLEMENT_DLT_TOPIC).partitions(6).replicas(1).build();
    }

    /**
     * Failed records (unknown transaction, unreadable payload, database errors) are retried with exponential backoff
     * (3 retries, 500 ms doubling) and then published to the dead-letter topic with the same key.
     */
    @Bean
    public CommonErrorHandler settlementErrorHandler(KafkaOperations<Object, Object> kafkaOperations) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaOperations,
                (record, exception) -> new TopicPartition(SETTLEMENT_DLT_TOPIC, -1));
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
