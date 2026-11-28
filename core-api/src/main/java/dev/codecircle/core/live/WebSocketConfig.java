package dev.codecircle.core.live;

import dev.codecircle.core.room.RoomService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import tools.jackson.databind.json.JsonMapper;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final RoomService rooms;
    private final LocalRoomSockets sockets;
    private final JsonMapper json;
    private final JwtDecoder jwtDecoder;
    private final String[] allowedOrigins;

    public WebSocketConfig(RoomService rooms, LocalRoomSockets sockets, JsonMapper json, JwtDecoder jwtDecoder,
                           @Value("${codecircle.ws.allowed-origins}") String[] allowedOrigins) {
        this.rooms = rooms;
        this.sockets = sockets;
        this.json = json;
        this.jwtDecoder = jwtDecoder;
        this.allowedOrigins = allowedOrigins;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(new RoomSocketHandler(rooms, sockets, json), "/ws/rooms/*")
                .addInterceptors(new JwtHandshakeInterceptor(jwtDecoder))
                .setAllowedOriginPatterns(allowedOrigins);
    }

    @Configuration
    static class RedisListeners {
        @Bean
        RedisMessageListenerContainer redisMessageListenerContainer(RedisConnectionFactory connectionFactory) {
            RedisMessageListenerContainer container = new RedisMessageListenerContainer();
            container.setConnectionFactory(connectionFactory);
            return container;
        }
    }
}
