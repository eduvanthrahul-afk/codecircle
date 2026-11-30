package dev.codecircle.core.social;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Who is online and where, from a heartbeat the web app sends every few seconds while open.
 * One Redis key per user that expires on its own, so a closed tab goes offline without any
 * cleanup, and every API instance sees the same answer.
 */
@Service
public class PresenceService {

    /** Several missed heartbeats before someone shows as offline. */
    static final Duration TTL = Duration.ofSeconds(50);
    static final String PREFIX = "presence:";

    /** online: somewhere in the app; battle / study: in that room (roomCode is set). */
    public static final Set<String> ACTIVITIES = Set.of("online", "battle", "study");
    private static final Pattern ROOM_CODE = Pattern.compile("^[A-Z0-9]{6}$");

    public record Presence(String activity, String roomCode) {}

    private final StringRedisTemplate redis;

    public PresenceService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void heartbeat(UUID userId, String activity, String roomCode) {
        String a = activity != null && ACTIVITIES.contains(activity) ? activity : "online";
        String code = roomCode == null ? "" : roomCode.trim().toUpperCase();
        if (a.equals("online") || !ROOM_CODE.matcher(code).matches()) {
            a = "online";
            code = "";
        }
        redis.opsForValue().set(PREFIX + userId, a + "|" + code, TTL);
    }

    /** Only the users who are online appear in the map. */
    public Map<UUID, Presence> of(List<UUID> userIds) {
        Map<UUID, Presence> out = new HashMap<>();
        if (userIds.isEmpty()) return out;
        List<String> keys = new ArrayList<>(userIds.size());
        userIds.forEach(id -> keys.add(PREFIX + id));
        List<String> values = redis.opsForValue().multiGet(keys);
        if (values == null) return out;
        for (int i = 0; i < userIds.size(); i++) {
            Presence p = parse(values.get(i));
            if (p != null) out.put(userIds.get(i), p);
        }
        return out;
    }

    static Presence parse(String value) {
        if (value == null) return null;
        int bar = value.indexOf('|');
        if (bar < 0) return new Presence(value, null);
        String code = value.substring(bar + 1);
        return new Presence(value.substring(0, bar), code.isEmpty() ? null : code);
    }
}
