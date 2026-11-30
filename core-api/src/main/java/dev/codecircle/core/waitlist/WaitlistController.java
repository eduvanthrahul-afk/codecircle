package dev.codecircle.core.waitlist;

import dev.codecircle.core.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Locale;

/** Public endpoint behind the landing page's email form. */
@RestController
public class WaitlistController {

    static final int SIGNUPS_PER_HOUR_PER_IP = 10;

    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;

    public WaitlistController(JdbcTemplate jdbc, StringRedisTemplate redis) {
        this.jdbc = jdbc;
        this.redis = redis;
    }

    public record SignupRequest(@NotBlank @Email @Size(max = 254) String email) {}

    public record SignupResponse(boolean alreadyOnList) {}

    @PostMapping("/api/waitlist")
    public SignupResponse join(@Valid @RequestBody SignupRequest req, HttpServletRequest http) {
        // Unauthenticated, so cap sign-ups per address to keep bots from filling the table.
        String key = "waitlist:rl:" + http.getRemoteAddr();
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1) redis.expire(key, Duration.ofHours(1));
        if (count != null && count > SIGNUPS_PER_HOUR_PER_IP) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "too_many_signups", "Too many sign-ups from here. Try later.");
        }
        int inserted = jdbc.update("insert into waitlist (email) values (?) on conflict do nothing",
                req.email().trim().toLowerCase(Locale.ROOT));
        return new SignupResponse(inserted == 0);
    }
}
