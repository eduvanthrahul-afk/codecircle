package dev.codecircle.core.live;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The sockets connected to this instance, grouped by room. The instance subscribes to a
 * room's Redis channel only while it has at least one socket in that room, so traffic
 * per instance grows with its own sockets, not with the total number of rooms.
 */
@Component
public class LocalRoomSockets implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(LocalRoomSockets.class);

    /** A client that can't take a message within this time, or lets this much pile up, is dropped. */
    static final int SEND_TIME_LIMIT_MS = 5_000;
    static final int BUFFER_LIMIT_BYTES = 256 * 1024;

    private final Map<String, Map<String, WebSocketSession>> byRoom = new ConcurrentHashMap<>();
    private final RedisMessageListenerContainer container;
    /**
     * One subscription change at a time. When many rooms subscribe and unsubscribe at once (everyone
     * reconnecting after a deploy), the container can lose some, and those rooms go silent.
     */
    private final ReentrantLock subscriptions = new ReentrantLock();

    public LocalRoomSockets(RedisMessageListenerContainer container, MeterRegistry meters) {
        this.container = container;
        Gauge.builder("codecircle.ws.sessions", this, LocalRoomSockets::sessionCount)
                .description("WebSocket sessions connected to this instance").register(meters);
        Gauge.builder("codecircle.ws.rooms", byRoom, Map::size)
                .description("Rooms with at least one socket on this instance").register(meters);
    }

    public void add(String code, WebSocketSession session) {
        // Spring's raw sessions aren't safe for concurrent sends; the decorator queues and bounds them.
        WebSocketSession safe = new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, BUFFER_LIMIT_BYTES);
        byRoom.compute(code, (k, sessions) -> {
            if (sessions == null) {
                sessions = new ConcurrentHashMap<>();
                subscribe(code);
            }
            sessions.put(session.getId(), safe);
            return sessions;
        });
    }

    public void remove(String code, WebSocketSession session) {
        byRoom.computeIfPresent(code, (k, sessions) -> {
            sessions.remove(session.getId());
            if (sessions.isEmpty()) {
                unsubscribe(code);
                return null;
            }
            return sessions;
        });
    }

    private void subscribe(String code) {
        subscriptions.lock();
        try {
            container.addMessageListener(this, new ChannelTopic(RedisRoomEvents.CHANNEL_PREFIX + code));
        } finally {
            subscriptions.unlock();
        }
    }

    private void unsubscribe(String code) {
        subscriptions.lock();
        try {
            container.removeMessageListener(this, new ChannelTopic(RedisRoomEvents.CHANNEL_PREFIX + code));
        } finally {
            subscriptions.unlock();
        }
    }

    /** Sends to one socket through its thread-safe wrapper. */
    public void sendTo(String code, WebSocketSession session, String payload) {
        Map<String, WebSocketSession> sessions = byRoom.get(code);
        WebSocketSession safe = sessions == null ? null : sessions.get(session.getId());
        if (safe != null) {
            send(code, safe, payload);
        }
    }

    /** A room event arrived from Redis (published by any instance). */
    @Override
    public void onMessage(Message message, byte[] pattern) {
        String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        String code = channel.substring(RedisRoomEvents.CHANNEL_PREFIX.length());
        broadcast(code, new String(message.getBody(), StandardCharsets.UTF_8));
    }

    void broadcast(String code, String payload) {
        Map<String, WebSocketSession> sessions = byRoom.get(code);
        if (sessions != null) {
            sessions.values().forEach(s -> send(code, s, payload));
        }
    }

    int sessionCount() {
        return byRoom.values().stream().mapToInt(Map::size).sum();
    }

    private void send(String code, WebSocketSession session, String payload) {
        try {
            session.sendMessage(new TextMessage(payload));
        } catch (IOException | RuntimeException e) {
            // Slow or broken client: drop it rather than letting it hold up everyone else.
            log.debug("Dropping socket {} in room {}: {}", session.getId(), code, e.toString());
            remove(code, session);
            try {
                session.close(CloseStatus.SESSION_NOT_RELIABLE);
            } catch (IOException ignored) {
                // already gone
            }
        }
    }
}
