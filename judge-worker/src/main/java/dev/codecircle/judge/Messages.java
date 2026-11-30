package dev.codecircle.judge;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Kafka payloads. Must match core-api's RunService records field for field. */
public final class Messages {

    private Messages() {}

    public static final String RUN_REQUESTED = "code.run.requested";
    public static final String RUN_COMPLETED = "code.run.completed";

    public record TestCase(String input, String expected) {}

    /** tests: null or empty for a plain run on stdin. */
    public record RunRequested(UUID runId, String roomCode, UUID userId, String username, String language,
                               String source, String stdin, Instant requestedAt, List<TestCase> tests) {}

    public record RunCompleted(UUID runId, String roomCode, UUID userId, String username, String language,
                               String status, Integer exitCode, String stdout, String stderr, long timeMs,
                               boolean truncated, List<DockerSandbox.TestResult> tests) {}
}
