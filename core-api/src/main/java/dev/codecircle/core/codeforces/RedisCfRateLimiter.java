package dev.codecircle.core.codeforces;

import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Cluster-wide "one call per interval" limiter.
 *
 * <p>A caller owns the next slot if it manages {@code SET cf:ratelimit 1 NX PX interval}.
 * Everyone else waits for the key to expire and tries again. Redis evaluates SET NX
 * atomically, so at most one caller per interval wins, however many instances are running.
 */
public class RedisCfRateLimiter implements CfRateLimiter {

    static final String KEY = "cf:ratelimit";

    private final StringRedisTemplate redis;
    private final Duration interval;

    public RedisCfRateLimiter(StringRedisTemplate redis, Duration interval) {
        this.redis = redis;
        this.interval = interval;
    }

    @Override
    public void acquire() throws InterruptedException {
        while (true) {
            Boolean won = redis.opsForValue().setIfAbsent(KEY, "1", interval);
            if (Boolean.TRUE.equals(won)) {
                return;
            }
            Long ttlMs = redis.getExpire(KEY, java.util.concurrent.TimeUnit.MILLISECONDS);
            long wait = (ttlMs == null || ttlMs < 0) ? 50 : ttlMs;
            // Jitter so waiting callers don't all retry in the same millisecond.
            Thread.sleep(wait + ThreadLocalRandom.current().nextLong(5, 50));
        }
    }
}
