package dev.codecircle.core.user;

import dev.codecircle.core.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
public class MeController {

    private final UserRepository users;

    public MeController(UserRepository users) {
        this.users = users;
    }

    @GetMapping("/api/me")
    public MeResponse me(@AuthenticationPrincipal Jwt jwt) {
        User u = users.findById(UUID.fromString(jwt.getSubject()))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "user_not_found", "Account no longer exists"));
        return new MeResponse(u.getId(), u.getUsername(), u.getEmail(), u.getRating(), u.getCreatedAt());
    }

    public record MeResponse(UUID id, String username, String email, int rating, Instant createdAt) {}
}
