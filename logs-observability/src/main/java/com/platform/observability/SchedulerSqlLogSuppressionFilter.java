package com.platform.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.Marker;

/**
 * Silences SQL statement and bind-parameter logging on background scheduler threads ({@code scheduling-*}) unless the
 * event is {@code WARN} or higher. Idle pollers (such as the outbox sweeper) would otherwise print their SQL every
 * cycle. HTTP request threads and all non-SQL loggers are untouched.
 */
public class SchedulerSqlLogSuppressionFilter extends TurboFilter {

    private static final String SCHEDULER_THREAD_PREFIX = "scheduling-";
    private static final String[] SQL_LOGGER_PREFIXES = {
            "org.hibernate.SQL",
            "org.hibernate.orm.jdbc",
            "org.springframework.jdbc.core"
    };

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params, Throwable throwable) {
        boolean isWarnOrAbove = level == null || level.isGreaterOrEqual(Level.WARN);
        if (isWarnOrAbove) {
            return FilterReply.NEUTRAL;
        }
        boolean isSchedulerSqlLog = isSqlLogger(logger.getName())
                && Thread.currentThread().getName().startsWith(SCHEDULER_THREAD_PREFIX);
        if (isSchedulerSqlLog) {
            return FilterReply.DENY;
        }
        return FilterReply.NEUTRAL;
    }

    private static boolean isSqlLogger(String name) {
        for (String prefix : SQL_LOGGER_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
