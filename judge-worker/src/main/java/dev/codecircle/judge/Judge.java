package dev.codecircle.judge;

import dev.codecircle.judge.Messages.RunCompleted;
import dev.codecircle.judge.Messages.RunRequested;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/** Consumes code.run.requested, runs each job in the sandbox, publishes code.run.completed. */
@Component
public class Judge {

    private static final Logger log = LoggerFactory.getLogger(Judge.class);

    private final DockerSandbox sandbox;
    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;

    public Judge(DockerSandbox sandbox, KafkaTemplate<String, String> kafka, JsonMapper json) {
        this.sandbox = sandbox;
        this.kafka = kafka;
        this.json = json;
    }

    @KafkaListener(topics = Messages.RUN_REQUESTED, groupId = "judge", concurrency = "${judge.concurrency}")
    public void on(String payload) {
        RunRequested job = json.readValue(payload, RunRequested.class);
        RunCompleted result = judge(job);
        kafka.send(Messages.RUN_COMPLETED, job.roomCode(), json.writeValueAsString(result));
    }

    RunCompleted judge(RunRequested job) {
        if (job.tests() != null && !job.tests().isEmpty()) {
            return judgeTests(job);
        }
        DockerSandbox.Result r;
        try {
            r = Language.of(job.language())
                    .map(lang -> sandbox.run(lang, job.source(), job.stdin()))
                    .orElseGet(() -> new DockerSandbox.Result("SANDBOX_ERROR", null, "", "Unsupported language: " + job.language(), 0, false));
        } catch (RuntimeException e) {
            // Always answer: a job that throws would otherwise be retried and hold up the partition.
            log.error("run {} failed in the worker", job.runId(), e);
            r = new DockerSandbox.Result("SANDBOX_ERROR", null, "", "The runner hit an internal error.", 0, false);
        }
        log.info("run {} ({}) in room {}: {} in {} ms", job.runId(), job.language(), job.roomCode(), r.status(), r.timeMs());
        return new RunCompleted(job.runId(), job.roomCode(), job.userId(), job.username(), job.language(),
                r.status(), r.exitCode(), r.stdout(), r.stderr(), r.timeMs(), r.truncated(), null);
    }

    private RunCompleted judgeTests(RunRequested job) {
        List<DockerSandbox.Test> tests = job.tests().stream()
                .map(t -> new DockerSandbox.Test(t.input() == null ? "" : t.input(), t.expected() == null ? "" : t.expected()))
                .toList();
        DockerSandbox.TestsResult r;
        try {
            r = Language.of(job.language())
                    .map(lang -> sandbox.runTests(lang, job.source(), tests))
                    .orElseGet(() -> new DockerSandbox.TestsResult("SANDBOX_ERROR", "Unsupported language: " + job.language(), List.of()));
        } catch (RuntimeException e) {
            log.error("test run {} failed in the worker", job.runId(), e);
            r = new DockerSandbox.TestsResult("SANDBOX_ERROR", "The runner hit an internal error.", List.of());
        }
        long ms = r.tests().stream().mapToLong(DockerSandbox.TestResult::timeMs).max().orElse(0);
        log.info("test run {} ({}, {} tests) in room {}: {}", job.runId(), job.language(), tests.size(), job.roomCode(), r.status());
        return new RunCompleted(job.runId(), job.roomCode(), job.userId(), job.username(), job.language(),
                r.status(), null, "", r.stderr(), ms, false, r.tests());
    }

    @Configuration
    static class Wiring {
        @Bean
        DockerSandbox dockerSandbox(@Value("${judge.docker}") String docker,
                                    @Value("${judge.wall-timeout}") Duration wallTimeout) {
            return new DockerSandbox(new ProcessRunner.Host(), docker, wallTimeout);
        }
    }

    /** Pull the language images up front so the first run doesn't wait for a download. */
    @Component
    static class ImagePuller {
        private final String docker;
        private final boolean enabled;

        ImagePuller(@Value("${judge.docker}") String docker, @Value("${judge.pull-images-on-start}") boolean enabled) {
            this.docker = docker;
            this.enabled = enabled;
        }

        /** The C++ image is built here, not published, so a failed pull is fine when it's present. */
        private boolean isLocal(String image) throws IOException {
            return new ProcessRunner.Host().run(List.of(docker, "image", "inspect", image), Duration.ofSeconds(30), 4096, 4096)
                    .exitCode() == 0;
        }

        @EventListener(ApplicationReadyEvent.class)
        void pull() {
            if (!enabled) return;
            Thread.ofVirtual().name("image-pull").start(() -> {
                for (Language l : Language.values()) {
                    try {
                        var out = new ProcessRunner.Host().run(List.of(docker, "pull", l.image), Duration.ofMinutes(10), 4096, 4096);
                        if (out.exitCode() == 0) log.info("Image ready: {}", l.image);
                        else if (isLocal(l.image)) log.info("Image ready (local): {}", l.image);
                        else log.error("Couldn't pull {}: {}", l.image, out.stderr().strip());
                    } catch (Exception e) {
                        log.error("Docker isn't available ({}). Runs will fail with SANDBOX_ERROR until it is.", e.getMessage());
                        return;
                    }
                }
            });
        }
    }
}
