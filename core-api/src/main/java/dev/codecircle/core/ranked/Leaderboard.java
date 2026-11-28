package dev.codecircle.core.ranked;

import dev.codecircle.core.common.RedisLease;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Global leaderboard in a Redis sorted set (score = rating). Reads are O(log n) and never
 * touch Postgres for ordering; Postgres stays the source of truth and the set is rebuilt
 * from it if Redis comes up empty.
 */
@Component
public class Leaderboard {

    private static final Logger log = LoggerFactory.getLogger(Leaderboard.class);
    static final String KEY = "lb:global";
    public static final int MAX_PAGE = 100;

    public record Entry(long rank, UUID userId, String username, int rating, int games) {}

    public record Page(List<Entry> entries, long total, Entry me) {}

    private final StringRedisTemplate redis;
    private final UserRepository users;

    public Leaderboard(StringRedisTemplate redis, UserRepository users) {
        this.redis = redis;
        this.users = users;
    }

    public void update(UUID userId, int rating) {
        redis.opsForZSet().add(KEY, userId.toString(), rating);
    }

    public Page page(int offset, int limit, UUID me) {
        int size = Math.min(Math.max(limit, 1), MAX_PAGE);
        int from = Math.max(offset, 0);
        Set<TypedTuple<String>> rows = redis.opsForZSet().reverseRangeWithScores(KEY, from, from + size - 1);
        Long total = redis.opsForZSet().zCard(KEY);

        List<UUID> ids = new ArrayList<>();
        if (rows != null) rows.forEach(r -> ids.add(UUID.fromString(r.getValue())));
        Set<UUID> lookup = new HashSet<>(ids);
        if (me != null) lookup.add(me);
        Map<UUID, User> byId = users.findAllById(lookup).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        List<Entry> entries = new ArrayList<>();
        long rank = from + 1;
        for (UUID id : ids) {
            User u = byId.get(id);
            if (u != null) entries.add(new Entry(rank, id, u.getUsername(), u.getRating(), u.getRankedGames()));
            rank++;
        }

        Entry mine = null;
        if (me != null) {
            Long r = redis.opsForZSet().reverseRank(KEY, me.toString());
            User u = byId.get(me);
            if (r != null && u != null) mine = new Entry(r + 1, me, u.getUsername(), u.getRating(), u.getRankedGames());
        }
        return new Page(entries, total == null ? 0 : total, mine);
    }

    /** Redis was flushed or this is a fresh deployment: rebuild from Postgres. */
    @EventListener(ApplicationReadyEvent.class)
    public void rebuildIfEmpty() {
        Long size = redis.opsForZSet().zCard(KEY);
        if (size != null && size > 0) return;
        if (!new RedisLease(redis, "lock:leaderboard-rebuild", Duration.ofMinutes(1)).hold()) return;
        List<User> ranked = users.findRanked();
        ranked.forEach(u -> update(u.getId(), u.getRating()));
        if (!ranked.isEmpty()) log.info("Rebuilt leaderboard with {} players", ranked.size());
    }
}
