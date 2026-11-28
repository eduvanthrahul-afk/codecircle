package dev.codecircle.core.common;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Leader election for jobs that must run on one instance at a time. The holder renews
 * the lease on every run; if it dies, the lease expires and another instance takes over.
 */
public class RedisLease {

    /** Renew only if we still own it: get-and-expire in one atomic step. */
    private static final DefaultRedisScript<Long> RENEW = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final String key;
    private final Duration ttl;
    private final String owner = UUID.randomUUID().toString();

    public RedisLease(StringRedisTemplate redis, String key, Duration ttl) {
        this.redis = redis;
        this.key = key;
        this.ttl = ttl;
    }

    /** True if this instance holds the lease (taking or renewing it). */
    public boolean hold() {
        if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, owner, ttl))) {
            return true;
        }
        Long renewed = redis.execute(RENEW, List.of(key), owner, String.valueOf(ttl.toMillis()));
        return renewed != null && renewed == 1L;
    }
}
