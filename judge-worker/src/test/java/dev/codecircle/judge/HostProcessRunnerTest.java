package dev.codecircle.judge;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Exercises the real ProcessBuilder path with a child JVM (no Docker needed). */
class HostProcessRunnerTest {

    private static String java;
    private static Path program;

    @BeforeAll
    static void writeProgram() throws Exception {
        java = ProcessHandle.current().info().command().orElse("java");
        program = Files.createTempFile("Child", ".java");
        Files.writeString(program, """
                public class Child {
                    public static void main(String[] a) throws Exception {
                        switch (a[0]) {
                            case "flood" -> { var s = "x".repeat(1000); for (int i = 0; i < 1000; i++) System.out.print(s); }
                            case "sleep" -> Thread.sleep(60_000);
                            case "fail"  -> { System.err.print("boom"); System.exit(3); }
                        }
                    }
                }""");
    }

    private ProcessRunner.Output run(String mode, Duration timeout) throws Exception {
        return new ProcessRunner.Host().run(List.of(java, program.toString(), mode), timeout, 64 * 1024, 1024);
    }

    @Test
    void capsOutputButKeepsDraining() throws Exception {
        var out = run("flood", Duration.ofSeconds(30)); // 1 MB of output, 64 KB kept
        assertThat(out.exitCode()).isZero();
        assertThat(out.stdout()).hasSize(64 * 1024);
        assertThat(out.truncated()).isTrue();
    }

    @Test
    void killsAProcessThatRunsTooLong() throws Exception {
        long start = System.nanoTime();
        var out = run("sleep", Duration.ofSeconds(3));
        assertThat(out.timedOut()).isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(15));
    }

    @Test
    void reportsExitCodeAndStderr() throws Exception {
        var out = run("fail", Duration.ofSeconds(30));
        assertThat(out.exitCode()).isEqualTo(3);
        assertThat(out.stderr()).isEqualTo("boom");
    }
}
