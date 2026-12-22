package com.platform.identity.config;

import com.platform.observability.KafkaContextInterceptor;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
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

    @Bean
    public NewTopic usersEventsTopic(@Value("${platform.identity.topics.users-events}") String name) {
        return TopicBuilder.name(name).partitions(6).replicas(1).build();
    }

    @Bean
    public NewTopic walletLifecycleTopic(@Value("${platform.identity.topics.wallet-lifecycle}") String name) {
        return TopicBuilder.name(name).partitions(6).replicas(1).build();
    }

    @Bean
    public NewTopic walletLifecycleDeadLetterTopic(
            @Value("${platform.identity.topics.wallet-lifecycle-dlt}") String name) {
        return TopicBuilder.name(name).partitions(6).replicas(1).build();
    }

    /** Unreadable or failing records are retried 3 times (500 ms doubling) and then published to the dead-letter topic. */
    @Bean
    public CommonErrorHandler walletLifecycleErrorHandler(KafkaOperations<Object, Object> kafkaOperations,
            @Value("${platform.identity.topics.wallet-lifecycle-dlt}") String deadLetterTopic) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaOperations,
                (record, exception) -> new TopicPartition(deadLetterTopic, -1));
        ExponentialBackOff backOff = new ExponentialBackOff(500L, 2.0);
        backOff.setMaxElapsedTime(3_500L);
        return new DefaultErrorHandler(recoverer, backOff);
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<Object, Object> kafkaListenerContainerFactory(
            ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
            ConsumerFactory<Object, Object> consumerFactory,
            KafkaContextInterceptor<Object, Object> kafkaContextInterceptor,
            CommonErrorHandler walletLifecycleErrorHandler) {
        ConcurrentKafkaListenerContainerFactory<Object, Object> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        configurer.configure(factory, consumerFactory);
        factory.setRecordInterceptor(kafkaContextInterceptor);
        factory.setCommonErrorHandler(walletLifecycleErrorHandler);
        return factory;
    }
}
