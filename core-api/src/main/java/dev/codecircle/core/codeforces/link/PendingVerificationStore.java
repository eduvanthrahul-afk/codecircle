package dev.codecircle.core.codeforces.link;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Short-lived "this user is trying to prove they own this handle" records. */
public interface PendingVerificationStore {

    record Pending(String handle, Instant startedAt) {}

    void put(UUID userId, Pending pending, Duration ttl);

    Optional<Pending> get(UUID userId);

    void remove(UUID userId);
}
