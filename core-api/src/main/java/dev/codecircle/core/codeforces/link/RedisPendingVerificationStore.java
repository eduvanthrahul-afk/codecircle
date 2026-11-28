package dev.codecircle.core.codeforces.link;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Stored as a Redis hash with a TTL, so abandoned attempts clean themselves up. */
@Component
public class RedisPendingVerificationStore implements PendingVerificationStore {

    private final StringRedisTemplate redis;

    public RedisPendingVerificationStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    private static String key(UUID userId) {
        return "cf:verify:" + userId;
    }

    @Override
    public void put(UUID userId, Pending pending, Duration ttl) {
        String key = key(userId);
        redis.opsForHash().putAll(key, Map.of(
                "handle", pending.handle(),
                "startedAt", Long.toString(pending.startedAt().getEpochSecond())));
        redis.expire(key, ttl);
    }

    @Override
    public Optional<Pending> get(UUID userId) {
        Map<Object, Object> h = redis.opsForHash().entries(key(userId));
        if (h.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Pending(
                (String) h.get("handle"),
                Instant.ofEpochSecond(Long.parseLong((String) h.get("startedAt")))));
    }

    @Override
    public void remove(UUID userId) {
        redis.delete(key(userId));
    }
}
