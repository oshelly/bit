package com.platform.observability;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerInterceptor;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.listener.RecordInterceptor;

import java.nio.charset.StandardCharsets;
import java.util.Map;

public class KafkaContextInterceptor<K, V>
        implements ProducerInterceptor<K, V>, RecordInterceptor<K, V> {

    @Override
    public ProducerRecord<K, V> onSend(ProducerRecord<K, V> record) {
        addHeaderIfPresent(record, LogContext.TID, LogContext.getTid());
        addHeaderIfPresent(record, LogContext.SID, LogContext.getSid());
        return record;
    }

    @Override
    public ConsumerRecord<K, V> intercept(ConsumerRecord<K, V> record, Consumer<K, V> consumer) {
        String tid = extractHeader(record, LogContext.TID);
        String sid = extractHeader(record, LogContext.SID);
        LogContext.init(tid, sid);
        return record;
    }

    @Override
    public void afterRecord(ConsumerRecord<K, V> record, Consumer<K, V> consumer) {
        LogContext.clear();
    }

    @Override
    public void onAcknowledgement(RecordMetadata metadata, Exception exception) {
    }

    @Override
    public void close() {
    }

    @Override
    public void configure(Map<String, ?> configs) {
    }

    private void addHeaderIfPresent(ProducerRecord<K, V> record, String key, String value) {
        if (value != null && !value.isBlank()) {
            record.headers().remove(key);
            record.headers().add(key, value.getBytes(StandardCharsets.UTF_8));
        }
    }

    private String extractHeader(ConsumerRecord<K, V> record, String key) {
        Header header = record.headers().lastHeader(key);
        return header != null ? new String(header.value(), StandardCharsets.UTF_8) : null;
    }
}
