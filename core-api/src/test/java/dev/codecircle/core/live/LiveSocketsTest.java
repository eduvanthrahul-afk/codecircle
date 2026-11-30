package dev.codecircle.core.live;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LiveSocketsTest {

    private final RedisMessageListenerContainer container = mock(RedisMessageListenerContainer.class);
    private final LocalRoomSockets sockets = new LocalRoomSockets(container, new SimpleMeterRegistry());

    private static WebSocketSession session(String id) {
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.getId()).thenReturn(id);
        when(s.isOpen()).thenReturn(true);
        return s;
    }

    @Test
    void subscribesOncePerRoomAndUnsubscribesWhenTheLastSocketLeaves() {
        WebSocketSession a = session("a"), b = session("b");
        ChannelTopic topic = new ChannelTopic("room:ABC234");

        sockets.add("ABC234", a);
        sockets.add("ABC234", b);
        verify(container, times(1)).addMessageListener(sockets, topic);

        sockets.remove("ABC234", a);
        verify(container, never()).removeMessageListener(sockets, topic);
        sockets.remove("ABC234", b);
        verify(container).removeMessageListener(sockets, topic);
        assertThat(sockets.sessionCount()).isZero();
    }

    @Test
    void broadcastReachesOnlyThatRoom() throws IOException {
        WebSocketSession inRoom = session("a"), elsewhere = session("b");
        sockets.add("ABC234", inRoom);
        sockets.add("XYZ789", elsewhere);

        sockets.broadcast("ABC234", "{\"type\":\"verdict\"}");

        verify(inRoom).sendMessage(new TextMessage("{\"type\":\"verdict\"}"));
        verify(elsewhere, never()).sendMessage(any());
    }

    @Test
    void brokenSocketIsDroppedWithoutAffectingOthers() throws IOException {
        WebSocketSession broken = session("a"), fine = session("b");
        org.mockito.Mockito.doThrow(new IOException("reset")).when(broken).sendMessage(any());
        sockets.add("ABC234", broken);
        sockets.add("ABC234", fine);

        sockets.broadcast("ABC234", "x");

        verify(fine).sendMessage(new TextMessage("x"));
        assertThat(sockets.sessionCount()).isEqualTo(1);
    }

    @Test
    void handshakeNeedsAValidToken() {
        JwtDecoder decoder = mock(JwtDecoder.class);
        UUID user = UUID.randomUUID();
        when(decoder.decode("good")).thenReturn(Jwt.withTokenValue("good").header("alg", "HS256")
                .subject(user.toString()).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build());
        when(decoder.decode("bad")).thenThrow(new BadJwtException("expired"));
        JwtHandshakeInterceptor interceptor = new JwtHandshakeInterceptor(decoder);

        Map<String, Object> attrs = new HashMap<>();
        assertThat(interceptor.beforeHandshake(request("/ws/rooms/abc234?token=good"), mock(ServerHttpResponse.class),
                null, attrs)).isTrue();
        assertThat(attrs).containsEntry(JwtHandshakeInterceptor.USER_ID, user)
                .containsEntry(JwtHandshakeInterceptor.ROOM_CODE, "ABC234");

        ServerHttpResponse rejected = mock(ServerHttpResponse.class);
        assertThat(interceptor.beforeHandshake(request("/ws/rooms/abc234?token=bad"), rejected, null,
                new HashMap<>())).isFalse();
        verify(rejected).setStatusCode(HttpStatus.UNAUTHORIZED);

        assertThat(interceptor.beforeHandshake(request("/ws/rooms/abc234"), mock(ServerHttpResponse.class), null,
                new HashMap<>())).isFalse();
    }

    private static ServerHttpRequest request(String pathAndQuery) {
        ServerHttpRequest r = mock(ServerHttpRequest.class);
        when(r.getURI()).thenReturn(URI.create("http://localhost:8080" + pathAndQuery));
        return r;
    }
}
