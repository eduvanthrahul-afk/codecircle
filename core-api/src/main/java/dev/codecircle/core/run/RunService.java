package dev.codecircle.core.run;

import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.events.KafkaEvents;
import dev.codecircle.core.events.Topics;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomCodes;
import dev.codecircle.core.room.RoomEvents;
import dev.codecircle.core.room.RoomEvents.RoomEvent;
import dev.codecircle.core.room.RoomMember;
import dev.codecircle.core.room.RoomMemberRepository;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.room.RoomService;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The study room's Run button. The API never runs code itself: it validates, rate-limits
 * and queues the job on Kafka, so a burst of Run presses waits in the queue instead of
 * piling up on the API.
 */
public class RunService {

    private static final Logger log = LoggerFactory.getLogger(RunService.class);

    public static final Set<String> LANGUAGES = Set.of("cpp", "java", "python");
    public static final int MAX_SOURCE_BYTES = 64 * 1024;
    public static final int MAX_STDIN_BYTES = 64 * 1024;
    public static final int RUNS_PER_MINUTE = 10;
    public static final int MAX_TESTS = 10;
    public static final int MAX_TESTS_BYTES = 128 * 1024;

    /** A sample test: the program gets input on stdin, and passes if it prints expected (whitespace-trimmed). */
    public record TestCase(String input, String expected) {}

    /** tests: when non-empty, the judge compiles once and runs every test instead of stdin. */
    public record RunRequested(UUID runId, String roomCode, UUID userId, String username, String language,
                               String source, String stdin, Instant requestedAt, List<TestCase> tests) {}

    /** status: PASSED, WRONG_ANSWER, RUNTIME_ERROR, TIME_LIMIT, MEMORY_LIMIT */
    public record TestResult(int index, String status, String stdout, String stderr, long timeMs, boolean truncated) {}

    /**
     * status: OK, COMPILE_ERROR, RUNTIME_ERROR, TIME_LIMIT, MEMORY_LIMIT, SANDBOX_ERROR; for a test
     * run, OK means every test passed and TESTS_FAILED that at least one didn't (see tests).
     */
    public record RunCompleted(UUID runId, String roomCode, UUID userId, String username, String language,
                               String status, Integer exitCode, String stdout, String stderr, long timeMs,
                               boolean truncated, List<TestResult> tests) {}

    /** ahead: unfinished runs in front of this one when it was queued (an estimate). */
    public record RunAccepted(UUID runId, long ahead) {}

    private final RoomRepository rooms;
    private final RoomMemberRepository members;
    private final UserRepository users;
    private final RoomService roomService;
    private final RoomEvents roomEvents;
    private final KafkaEvents kafka;
    private final StringRedisTemplate redis;
    private final RunQueue queue;
    private final Clock clock;

    public RunService(RoomRepository rooms, RoomMemberRepository members, UserRepository users,
                      RoomService roomService, RoomEvents roomEvents, KafkaEvents kafka,
                      StringRedisTemplate redis, RunQueue queue, Clock clock) {
        this.rooms = rooms;
        this.members = members;
        this.users = users;
        this.roomService = roomService;
        this.roomEvents = roomEvents;
        this.kafka = kafka;
        this.redis = redis;
        this.queue = queue;
        this.clock = clock;
    }

    public RunAccepted request(UUID userId, String code, String language, String source, String stdin) {
        return request(userId, code, language, source, stdin, null);
    }

    public RunAccepted request(UUID userId, String code, String language, String source, String stdin,
                               List<TestCase> tests) {
        String normalized = RoomCodes.normalize(code);
        Room room = rooms.findByCode(normalized)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "room_not_found", "No room with that code"));
        if (room.getKind() != Room.Kind.STUDY) {
            throw new ApiException(HttpStatus.CONFLICT, "not_a_study_room", "Code runs only in study rooms");
        }
        if (!members.existsById(new RoomMember.Key(room.getId(), userId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "not_a_member", "Join the room first");
        }
        if (language == null || !LANGUAGES.contains(language)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_language", "Language must be cpp, java or python");
        }
        if (source == null || source.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "empty_source", "There's no code to run");
        }
        if (bytes(source) > MAX_SOURCE_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "source_too_large", "Code is limited to 64 KB");
        }
        String input = stdin == null ? "" : stdin;
        if (bytes(input) > MAX_STDIN_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "stdin_too_large", "Input is limited to 64 KB");
        }
        List<TestCase> cases = tests == null ? List.of() : tests;
        if (cases.size() > MAX_TESTS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "too_many_tests", "At most " + MAX_TESTS + " tests per run");
        }
        int testBytes = 0;
        for (TestCase t : cases) {
            if (t == null || t.input() == null || t.expected() == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_test", "Every test needs an input and an expected output");
            }
            testBytes += bytes(t.input()) + bytes(t.expected());
        }
        if (testBytes > MAX_TESTS_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "tests_too_large", "Tests are limited to 128 KB in all");
        }
        checkRateLimit(userId);

        User user = users.findById(userId).orElseThrow();
        RunRequested job = new RunRequested(UUID.randomUUID(), normalized, userId, user.getUsername(),
                language, source, input, clock.instant(), cases);
        long ahead = queue.add(job.runId());
        kafka.send(Topics.CODE_RUN_REQUESTED, normalized, job) // key = room, so one room's runs stay in order
                .whenComplete((ok, e) -> { if (e != null) queue.remove(job.runId()); });
        publish(normalized, "run_started", Map.of("runId", job.runId(), "username", user.getUsername(),
                "userId", userId, "language", language, "tests", cases.size(), "ahead", ahead));
        return new RunAccepted(job.runId(), ahead);
    }

    /** Unfinished runs in front of this one; 0 once it's next or done. */
    public long ahead(UUID runId) {
        return queue.ahead(runId);
    }

    /** Fan a finished run out to everyone in the room. */
    public void completed(RunCompleted result) {
        queue.remove(result.runId());
        publish(result.roomCode(), "run_result", result);
    }

    /** Fixed one-minute window per user in Redis, shared by every API instance. */
    private void checkRateLimit(UUID userId) {
        long minute = clock.millis() / 60_000;
        String key = "run:rl:" + userId + ":" + minute;
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1) {
            redis.expire(key, Duration.ofSeconds(90));
        }
        if (count != null && count > RUNS_PER_MINUTE) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "too_many_runs",
                    "That's " + RUNS_PER_MINUTE + " runs this minute. Give it a few seconds.");
        }
    }

    private void publish(String code, String type, Object detail) {
        try {
            roomEvents.publish(code, new RoomEvent(type, roomService.view(code), detail));
        } catch (RuntimeException e) {
            log.warn("Couldn't publish {} for room {}", type, code, e);
        }
    }

    private static int bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }
}
