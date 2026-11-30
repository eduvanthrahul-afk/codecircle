package dev.codecircle.core.live;

import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.room.RoomEvents.RoomEvent;
import dev.codecircle.core.room.RoomService;
import org.springframework.http.HttpStatus;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

/**
 * Live room updates over {@code /ws/rooms/<code>}. The server only pushes; clients change
 * things through the REST API. On connect the client gets a {@code snapshot} event with the
 * whole room, then one event per change.
 */
public class RoomSocketHandler extends TextWebSocketHandler {

    /** Custom close code: the room doesn't exist (or was closed). */
    static final CloseStatus ROOM_NOT_FOUND = new CloseStatus(4404, "room_not_found");
    /** Custom close code: the battle doesn't allow spectators and this user isn't playing. */
    static final CloseStatus FORBIDDEN = new CloseStatus(4403, "spectators_off");

    private final RoomService rooms;
    private final LocalRoomSockets sockets;
    private final JsonMapper json;

    public RoomSocketHandler(RoomService rooms, LocalRoomSockets sockets, JsonMapper json) {
        this.rooms = rooms;
        this.sockets = sockets;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String code = code(session);
        RoomService.RoomView view;
        try {
            view = rooms.view(code, (UUID) session.getAttributes().get(JwtHandshakeInterceptor.USER_ID));
        } catch (ApiException e) {
            session.close(e.getStatus() == HttpStatus.FORBIDDEN ? FORBIDDEN : ROOM_NOT_FOUND);
            return;
        }
        // Subscribe first, then send the snapshot: an event in between is sent twice at worst,
        // never missed. Every event carries the full room, so a repeat is harmless.
        sockets.add(code, session);
        sockets.sendTo(code, session, json.writeValueAsString(new RoomEvent("snapshot", view, null)));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        // Application-level keepalive, so idle proxies don't cut the connection.
        if ("ping".equals(message.getPayload())) {
            sockets.sendTo(code(session), session, "pong");
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sockets.remove(code(session), session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        sockets.remove(code(session), session);
    }

    private static String code(WebSocketSession session) {
        return (String) session.getAttributes().get(JwtHandshakeInterceptor.ROOM_CODE);
    }
}
