package com.platform.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.core.spi.FilterReply;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class SchedulerSqlLogSuppressionFilterTest {

    private final SchedulerSqlLogSuppressionFilter filter = new SchedulerSqlLogSuppressionFilter();
    private final LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();

    private FilterReply decide(String threadName, String loggerName, Level level) {
        AtomicReference<FilterReply> reply = new AtomicReference<>();
        Thread thread = new Thread(() -> reply.set(
                filter.decide(null, context.getLogger(loggerName), level, "msg", null, null)), threadName);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return reply.get();
    }

    @Test
    void deniesSqlDebugAndTraceOnSchedulerThreads() {
        assertThat(decide("scheduling-1", "org.hibernate.SQL", Level.DEBUG)).isEqualTo(FilterReply.DENY);
        assertThat(decide("scheduling-1", "org.springframework.jdbc.core.JdbcTemplate", Level.DEBUG))
                .isEqualTo(FilterReply.DENY);
        assertThat(decide("scheduling-2", "org.springframework.jdbc.core.StatementCreatorUtils", Level.TRACE))
                .isEqualTo(FilterReply.DENY);
        assertThat(decide("scheduling-1", "org.hibernate.orm.jdbc.bind", Level.TRACE)).isEqualTo(FilterReply.DENY);
    }

    @Test
    void keepsSqlWarnAndAboveOnSchedulerThreads() {
        assertThat(decide("scheduling-1", "org.hibernate.SQL", Level.WARN)).isEqualTo(FilterReply.NEUTRAL);
        assertThat(decide("scheduling-1", "org.springframework.jdbc.core.JdbcTemplate", Level.ERROR))
                .isEqualTo(FilterReply.NEUTRAL);
    }

    @Test
    void keepsFullSqlLoggingOnHttpRequestThreads() {
        assertThat(decide("http-nio-8080-exec-1", "org.hibernate.SQL", Level.DEBUG)).isEqualTo(FilterReply.NEUTRAL);
        assertThat(decide("http-nio-8080-exec-1", "org.springframework.jdbc.core.JdbcTemplate", Level.TRACE))
                .isEqualTo(FilterReply.NEUTRAL);
    }

    @Test
    void keepsApplicationLogsOnSchedulerThreads() {
        assertThat(decide("scheduling-1", "com.platform.core.service.OutboxService", Level.DEBUG))
                .isEqualTo(FilterReply.NEUTRAL);
    }
}
