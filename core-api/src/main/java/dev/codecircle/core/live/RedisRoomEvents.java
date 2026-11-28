package dev.codecircle.core.live;

import dev.codecircle.core.room.RoomEvents;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes room events on the Redis channel {@code room:<code>}. Every core-api instance
 * with sockets in that room is subscribed and forwards the event to them, so a player on
 * instance A sees what happened on instance B without sticky sessions.
 */
@Component
public class RedisRoomEvents implements RoomEvents {

    static final String CHANNEL_PREFIX = "room:";

    private final StringRedisTemplate redis;
    private final JsonMapper json;

    public RedisRoomEvents(StringRedisTemplate redis, JsonMapper json) {
        this.redis = redis;
        this.json = json;
    }

    @Override
    public void publish(String roomCode, RoomEvent event) {
        redis.convertAndSend(CHANNEL_PREFIX + roomCode, json.writeValueAsString(event));
    }
}
