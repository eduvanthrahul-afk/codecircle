package dev.codecircle.core.auth;

import dev.codecircle.core.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import javax.crypto.SecretKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenServiceTest {

    private final SecurityConfig config = new SecurityConfig();
    private final SecretKey key = config.jwtKey("test-secret-test-secret-test-secret-123");
    private final JwtDecoder decoder = config.jwtDecoder(key);

    @Test
    void issuedTokenRoundTripsThroughDecoder() {
        TokenService tokens = new TokenService(config.jwtEncoder(key), Duration.ofHours(1), Clock.systemUTC());
        User user = new User("rahul", "rahul@example.com", "hash");

        TokenService.IssuedToken issued = tokens.issue(user);
        Jwt jwt = decoder.decode(issued.value());

        assertThat(jwt.getSubject()).isEqualTo(user.getId().toString());
        assertThat(jwt.getClaimAsString("username")).isEqualTo("rahul");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo(TokenService.ISSUER);
    }

    @Test
    void expiredTokenIsRejected() {
        Clock past = Clock.fixed(Instant.now().minus(Duration.ofHours(2)), ZoneOffset.UTC);
        TokenService tokens = new TokenService(config.jwtEncoder(key), Duration.ofHours(1), past);

        String value = tokens.issue(new User("rahul", "rahul@example.com", "hash")).value();

        assertThatThrownBy(() -> decoder.decode(value)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenSignedWithAnotherKeyIsRejected() {
        SecretKey otherKey = config.jwtKey("another-secret-another-secret-another-1");
        TokenService forger = new TokenService(config.jwtEncoder(otherKey), Duration.ofHours(1), Clock.systemUTC());

        String value = forger.issue(new User("rahul", "rahul@example.com", "hash")).value();

        assertThatThrownBy(() -> decoder.decode(value)).isInstanceOf(JwtException.class);
    }

    @Test
    void shortSecretIsRefusedAtStartup() {
        assertThatThrownBy(() -> config.jwtKey("too-short"))
                .isInstanceOf(IllegalStateException.class);
    }
}
