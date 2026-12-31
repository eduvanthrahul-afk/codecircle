package dev.codecircle.core.run;

import dev.codecircle.core.events.KafkaEvents;
import dev.codecircle.core.events.Topics;
import dev.codecircle.core.room.RoomEvents;
import dev.codecircle.core.room.RoomMemberRepository;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.room.RoomService;
import dev.codecircle.core.user.UserRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

@RestController
public class RunController {

    private final RunService runs;

    public RunController(RunService runs) {
        this.runs = runs;
    }

    /** tests: optional sample tests to check instead of running once on stdin. */
    public record RunRequest(String language, String source, String stdin, List<RunService.TestCase> tests) {}

    /** 202: the run is queued; the result arrives as a run_result room event. */
    @PostMapping("/api/rooms/{code}/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RunService.RunAccepted run(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                      @RequestBody RunRequest req) {
        return runs.request(UUID.fromString(jwt.getSubject()), code, req.language(), req.source(), req.stdin(),
                req.tests());
    }

    public record QueuePosition(long ahead) {}

    /** Polled by the study room while a run waits. Run ids are random, so knowing one is enough. */
    @GetMapping("/api/runs/{runId}/position")
    public QueuePosition position(@PathVariable UUID runId) {
        return new QueuePosition(runs.ahead(runId));
    }

    @Component
    static class ResultConsumer {
        private final RunService runs;
        private final KafkaEvents events;

        ResultConsumer(RunService runs, KafkaEvents events) {
            this.runs = runs;
            this.events = events;
        }

        @KafkaListener(topics = Topics.CODE_RUN_COMPLETED, groupId = "core-api-runs")
        void on(String payload) {
            runs.completed(events.read(payload, RunService.RunCompleted.class));
        }
    }

    @Configuration
    static class Wiring {
        @Bean
        RunService runService(RoomRepository rooms, RoomMemberRepository members, UserRepository users,
                              RoomService roomService, RoomEvents roomEvents, KafkaEvents kafka,
                              StringRedisTemplate redis) {
            Clock clock = Clock.systemUTC();
            return new RunService(rooms, members, users, roomService, roomEvents, kafka, redis,
                    new RunQueue(redis, clock), clock);
        }
    }
}
