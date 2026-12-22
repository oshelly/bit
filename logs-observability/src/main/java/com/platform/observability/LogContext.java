package com.platform.observability;

import org.slf4j.MDC;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

public final class LogContext {

    public static final String TID = "TID";
    public static final String SID = "SID";

    private LogContext() {
    }

    public static void init(String tid, String sid) {
        MDC.put(TID, isPresent(tid) ? tid : UUID.randomUUID().toString());
        MDC.put(SID, isPresent(sid) ? sid : UUID.randomUUID().toString());
    }

    public static String getTid() {
        return MDC.get(TID);
    }

    public static String getSid() {
        return MDC.get(SID);
    }

    public static Scope withTag(String key, String value) {
        String previous = MDC.get(key);
        if (value != null) {
            MDC.put(key, value);
        }
        return () -> {
            if (previous != null) {
                MDC.put(key, previous);
            } else {
                MDC.remove(key);
            }
        };
    }

    public static Scope withTags(Map<String, String> tags) {
        boolean hasNoTags = tags == null || tags.isEmpty();
        if (hasNoTags) {
            return () -> {};
        }
        List<Scope> scopes = new ArrayList<>(tags.size());
        for (Map.Entry<String, String> entry : tags.entrySet()) {
            scopes.add(withTag(entry.getKey(), entry.getValue()));
        }
        return () -> {
            for (int i = scopes.size() - 1; i >= 0; i--) {
                scopes.get(i).close();
            }
        };
    }

    public static Runnable wrap(Runnable task) {
        Map<String, String> captured = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap();
            try {
                if (captured != null) {
                    MDC.setContextMap(captured);
                } else {
                    MDC.clear();
                }
                task.run();
            } finally {
                if (previous != null) {
                    MDC.setContextMap(previous);
                } else {
                    MDC.clear();
                }
            }
        };
    }

    public static <T> Callable<T> wrap(Callable<T> task) {
        Map<String, String> captured = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap();
            try {
                if (captured != null) {
                    MDC.setContextMap(captured);
                } else {
                    MDC.clear();
                }
                return task.call();
            } finally {
                if (previous != null) {
                    MDC.setContextMap(previous);
                } else {
                    MDC.clear();
                }
            }
        };
    }

    public static void clear() {
        MDC.clear();
    }

    private static boolean isPresent(String value) {
        return value != null && !value.isBlank();
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
