package dev.codecircle.core.auth;

import dev.codecircle.core.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * bcrypt is slow on purpose, so a burst of logins could take every core and slow down everyone
 * else. Only a few hashes run at once; the rest wait their turn, first come first served.
 */
public class PasswordHasher {

    private final PasswordEncoder encoder;
    private final Semaphore slots;
    private final Duration maxWait;

    public PasswordHasher(PasswordEncoder encoder, int maxConcurrent, Duration maxWait) {
        this.encoder = encoder;
        this.slots = new Semaphore(maxConcurrent, true);
        this.maxWait = maxWait;
    }

    public String encode(String password) {
        return withSlot(() -> encoder.encode(password));
    }

    public boolean matches(String password, String hash) {
        return withSlot(() -> encoder.matches(password, hash));
    }

    private <T> T withSlot(Supplier<T> work) {
        try {
            if (!slots.tryAcquire(maxWait.toMillis(), TimeUnit.MILLISECONDS)) {
                throw busy();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw busy();
        }
        try {
            return work.get();
        } finally {
            slots.release();
        }
    }

    private static ApiException busy() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "busy", "Lots of people are logging in. Try again in a moment.");
    }
}
