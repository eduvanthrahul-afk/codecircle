package dev.codecircle.core.battle;

import dev.codecircle.core.battle.BattleEvents.WatchRequested;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Who the poller is watching, in one Redis hash so a poll costs a single HGETALL.
 * Field {@code <problemKey>|<handle>} maps to {@code <roomId>|<startEpoch>|<endEpoch>}.
 */
@Component
public class CfWatchStore {

    static final String KEY = "cf:watch";
    /** Watches this long past their end are deleted, in case a room's cleanup was missed. */
    static final Duration STALE_AFTER = Duration.ofMinutes(10);

    public record Watch(UUID roomId, Instant startedAt, Instant endsAt) {}

    private final StringRedisTemplate redis;

    public CfWatchStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void add(WatchRequested w) {
        String value = w.roomId() + "|" + w.startedAt().getEpochSecond() + "|" + w.endsAt().getEpochSecond();
        Map<String, String> fields = new HashMap<>();
        for (String handle : w.handles()) {
            fields.put(field(w.problemKey(), handle), value);
        }
        redis.opsForHash().putAll(KEY, fields);
    }

    public void remove(String problemKey, Collection<String> handles) {
        if (handles.isEmpty()) {
            return;
        }
        redis.opsForHash().delete(KEY, handles.stream().map(h -> field(problemKey, h)).toArray());
    }

    /** All live watches by field. Stale ones are deleted on the way. */
    public Map<String, Watch> all(Instant now) {
        Map<String, Watch> live = new HashMap<>();
        List<Object> stale = new ArrayList<>();
        redis.opsForHash().entries(KEY).forEach((f, v) -> {
            Watch w = parse(v.toString());
            if (w == null || now.isAfter(w.endsAt().plus(STALE_AFTER))) {
                stale.add(f);
            } else {
                live.put(f.toString(), w);
            }
        });
        if (!stale.isEmpty()) {
            redis.opsForHash().delete(KEY, stale.toArray());
        }
        return live;
    }

    static String field(String problemKey, String handle) {
        return problemKey + "|" + handle.toLowerCase(Locale.ROOT);
    }

    static Watch parse(String value) {
        String[] p = value.split("\\|");
        if (p.length != 3) {
            return null;
        }
        try {
            return new Watch(UUID.fromString(p[0]), Instant.ofEpochSecond(Long.parseLong(p[1])),
                    Instant.ofEpochSecond(Long.parseLong(p[2])));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
