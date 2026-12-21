package com.platform.core.api;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Helpers for the registration, login and user endpoints. */
public abstract class AbstractAuthIntegrationTest extends AbstractApiIntegrationTest {

    protected static final String PASSWORD = "Sup3r-Secret-pw";

    protected static String registerJson(String phone, String name, String password, String timeZone) {
        StringBuilder json = new StringBuilder("{");
        json.append("\"phoneNumber\":\"").append(phone).append("\",");
        json.append("\"fullName\":\"").append(name).append("\",");
        json.append("\"password\":\"").append(password).append("\"");
        if (timeZone != null) {
            json.append(",\"timeZone\":\"").append(timeZone).append("\"");
        }
        return json.append("}").toString();
    }

    protected ResponseEntity<JsonNode> register(String phone) {
        return register(phone, "Dana Levi", PASSWORD, null);
    }

    protected ResponseEntity<JsonNode> register(String phone, String name, String password, String timeZone) {
        return post("/api/v1/auth/register", registerJson(phone, name, password, timeZone), null);
    }

    protected ResponseEntity<JsonNode> login(String phone, String password) {
        return post("/api/v1/auth/login", "{\"phoneNumber\":\"" + phone + "\",\"password\":\"" + password + "\"}", null);
    }

    /** Registers a fresh user and returns the 201 body. */
    protected JsonNode registeredUser() {
        ResponseEntity<JsonNode> response = register(com.platform.core.UserFixture.randomPhone());
        if (response.getStatusCode().value() != 201) {
            throw new IllegalStateException("Registration failed in test setup: " + response.getStatusCode());
        }
        return response.getBody();
    }

    /** Captures every log event emitted while the block runs (all loggers, root attached). */
    protected List<ILoggingEvent> captureLogs(Runnable block) {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        try {
            block.run();
            return new ArrayList<>(appender.list);
        } finally {
            root.detachAppender(appender);
        }
    }

    protected <T> List<T> concurrently(int threads, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return task.call();
            }));
        }
        ready.await();
        go.countDown();
        List<T> results = new ArrayList<>();
        for (Future<T> future : futures) {
            results.add(future.get(90, TimeUnit.SECONDS));
        }
        pool.shutdown();
        return results;
    }
}
