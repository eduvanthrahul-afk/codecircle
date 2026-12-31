package dev.codecircle.core.run;

import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

/**
 * Runs that haven't finished yet, oldest first, so people can see how many are ahead of theirs.
 * Kafka does the real queueing; this Redis sorted set only counts, and every API instance shares
 * it. The number is an estimate: partitions drain side by side, not strictly in this order.
 */
public class RunQueue {

    static final String KEY = "runs:unfinished";
    /** A run whose result never came back stops counting after this. */
    static final Duration FORGET_AFTER = Duration.ofMinutes(10);

    private final StringRedisTemplate redis;
    private final Clock clock;

    public RunQueue(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /** Adds a run and returns how many unfinished runs are ahead of it. */
    public long add(UUID runId) {
        long now = clock.millis();
        redis.opsForZSet().removeRangeByScore(KEY, 0, now - FORGET_AFTER.toMillis());
        redis.opsForZSet().add(KEY, runId.toString(), now);
        return ahead(runId);
    }

    /** 0 when the run is next, already finished or unknown. */
    public long ahead(UUID runId) {
        Long rank = redis.opsForZSet().rank(KEY, runId.toString());
        return rank == null ? 0 : rank;
    }

    public void remove(UUID runId) {
        redis.opsForZSet().remove(KEY, runId.toString());
    }
}
