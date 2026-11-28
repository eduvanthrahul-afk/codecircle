package dev.codecircle.judge;

import java.time.Instant;
import java.util.UUID;

/** Kafka payloads. Must match core-api's RunService records field for field. */
public final class Messages {

    private Messages() {}

    public static final String RUN_REQUESTED = "code.run.requested";
    public static final String RUN_COMPLETED = "code.run.completed";

    public record RunRequested(UUID runId, String roomCode, UUID userId, String username, String language,
                               String source, String stdin, Instant requestedAt) {}

    public record RunCompleted(UUID runId, String roomCode, UUID userId, String username, String language,
                               String status, Integer exitCode, String stdout, String stderr, long timeMs,
                               boolean truncated) {}
}
