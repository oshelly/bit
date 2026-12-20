package com.platform.core.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Opens the Redis connection and loads the Lua script at startup, so the first real transfer does not pay the
 * connection and script-load latency against the tight command timeout. A failure here never blocks startup:
 * the daily limit store fails closed at request time instead.
 */
@Component
public class RedisWarmup implements ApplicationRunner {

    private static final Logger LOGGER = LoggerFactory.getLogger(RedisWarmup.class);

    private final StringRedisTemplate redis;
    private final RedisScript<Long> dailyLimitCommitScript;

    public RedisWarmup(StringRedisTemplate redis, RedisScript<Long> dailyLimitCommitScript) {
        this.redis = redis;
        this.dailyLimitCommitScript = dailyLimitCommitScript;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            // Amount 0 never changes the limit; the key expires after 60 seconds.
            redis.execute(dailyLimitCommitScript, List.of("limit:warmup"), "0", "1", "60");
            LOGGER.info("Redis daily limit script warmed up");
        } catch (Exception e) {
            LOGGER.warn("Redis warm-up failed; the daily limit will fail closed until Redis is reachable", e);
        }
    }
}
