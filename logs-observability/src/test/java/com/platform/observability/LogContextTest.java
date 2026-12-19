package com.platform.observability;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

class LogContextTest {

    @AfterEach
    void tearDown() {
        LogContext.clear();
    }

    @Test
    void initializesAndRestoresScopedTagsDeterministically() {
        LogContext.init("tid-123", "sid-456");
        assertThat(LogContext.getTid()).isEqualTo("tid-123");
        assertThat(LogContext.getSid()).isEqualTo("sid-456");

        try (var ignored = LogContext.withTags(Map.of("flow", "P2P_TRANSFER", "step", "VALIDATE"))) {
            assertThat(org.slf4j.MDC.get("flow")).isEqualTo("P2P_TRANSFER");
            assertThat(org.slf4j.MDC.get("step")).isEqualTo("VALIDATE");
        }

        assertThat(org.slf4j.MDC.get("flow")).isNull();
        assertThat(org.slf4j.MDC.get("step")).isNull();
        assertThat(LogContext.getTid()).isEqualTo("tid-123");
    }

    @Test
    void propagatesMdcAcrossThreadsAndCleansUpAfterExecution() throws Exception {
        LogContext.init("tid-async", "sid-async");

        try (ExecutorService executor = Executors.newSingleThreadExecutor();
             var ignored = LogContext.withTag("customer_id", "cust-99")) {

            Callable<String> contextualTask =
                    LogContext.wrap(() -> LogContext.getTid() + ":" + org.slf4j.MDC.get("customer_id"));
            String workerTid = executor.submit(contextualTask).get();

            assertThat(workerTid).isEqualTo("tid-async:cust-99");

            String workerContextAfter = executor.submit(
                    () -> LogContext.getTid() + ":" + org.slf4j.MDC.get("customer_id")
            ).get();
            assertThat(workerContextAfter).isEqualTo("null:null");
        }
    }
}
