package dev.codecircle.core.auth;

import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserRepository users;
    private final PasswordHasher passwords;
    private final LoginLimiter limiter;
    private final TokenService tokens;

    public AuthController(UserRepository users, PasswordHasher passwords, LoginLimiter limiter, TokenService tokens) {
        this.users = users;
        this.passwords = passwords;
        this.limiter = limiter;
        this.tokens = tokens;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse register(@Valid @RequestBody RegisterRequest req) {
        if (users.usernameTaken(req.username())) {
            throw new ApiException(HttpStatus.CONFLICT, "username_taken", "That username is already taken");
        }
        if (users.emailTaken(req.email())) {
            throw new ApiException(HttpStatus.CONFLICT, "email_taken", "An account with that email already exists");
        }
        User user = new User(req.username(), req.email().trim(), passwords.encode(req.password()));
        try {
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            // Two simultaneous signups with the same name: the unique index decides.
            throw new ApiException(HttpStatus.CONFLICT, "account_exists", "Username or email already in use");
        }
        return AuthResponse.of(user, tokens.issue(user));
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
        String login = req.login().trim();
        Optional<User> found = users.findByLogin(login);
        // By id when the account exists, so its username and its email share one count.
        String account = found.map(u -> u.getId().toString()).orElse(login.toLowerCase(Locale.ROOT));
        String ip = http.getRemoteAddr();

        limiter.check(account, ip);
        User user = found.filter(u -> passwords.matches(req.password(), u.getPasswordHash())).orElseThrow(() -> {
            limiter.failed(account, ip);
            return new ApiException(HttpStatus.UNAUTHORIZED, "bad_credentials", "Wrong username or password");
        });
        limiter.succeeded(account, ip);
        return AuthResponse.of(user, tokens.issue(user));
    }

    public record RegisterRequest(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9_]{3,20}$",
                    message = "3-20 characters: letters, digits or underscore") String username,
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(min = 8, max = 72, message = "8-72 characters") String password) {}

    public record LoginRequest(@NotBlank @Size(max = 254) String login, @NotBlank String password) {}

    public record AuthResponse(String token, Instant expiresAt, UUID userId, String username, int rating) {
        static AuthResponse of(User u, TokenService.IssuedToken t) {
            return new AuthResponse(t.value(), t.expiresAt(), u.getId(), u.getUsername(), u.getRating());
        }
    }
}
