package dev.codecircle.judge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Runs untrusted code in a throwaway container. The source and input are mounted
 * read-only; the program compiles and runs in a small in-memory /tmp. The container
 * has no network, no capabilities, a memory cap with no swap, a process cap and runs
 * as nobody.
 *
 * <p>A short shell script inside the container reports the program's real exit code and
 * run time on a marker line at the end of stderr, so we can tell a timeout from an
 * out-of-memory kill without trusting how long the container took to start.
 */
public class DockerSandbox {

    public static final int MAX_STDOUT = 64 * 1024;
    public static final int MAX_STDERR = 16 * 1024;
    public static final String MEMORY = "256m";

    static final String MARKER = "@@cc:";
    private static final Pattern MARKER_LINE = Pattern.compile("\\n?" + Pattern.quote(MARKER) + "(CE|\\d+):(\\d+)\\s*$");

    public record Result(String status, Integer exitCode, String stdout, String stderr, long timeMs, boolean truncated) {}

    private final ProcessRunner runner;
    private final String docker;
    private final Duration wallTimeout;

    public DockerSandbox(ProcessRunner runner, String docker, Duration wallTimeout) {
        this.runner = runner;
        this.docker = docker;
        this.wallTimeout = wallTimeout;
    }

    public Result run(Language lang, String source, String stdin) {
        String name = "cc-run-" + UUID.randomUUID();
        Path box = null;
        try {
            box = Files.createTempDirectory("cc-run-");
            Files.writeString(box.resolve(lang.fileName), source, StandardCharsets.UTF_8);
            Files.writeString(box.resolve("input.txt"), stdin == null ? "" : stdin, StandardCharsets.UTF_8);
            makeReadable(box);

            ProcessRunner.Output out = runner.run(command(name, box, lang), wallTimeout, MAX_STDOUT, MAX_STDERR + 256);
            if (out.timedOut()) {
                kill(name); // the docker client died, but the container may still be running
                return new Result("TIME_LIMIT", null, out.stdout(), "Stopped after " + wallTimeout.toSeconds() + " s.", wallTimeout.toMillis(), out.truncated());
            }
            return interpret(lang, out);
        } catch (IOException e) {
            return new Result("SANDBOX_ERROR", null, "", "Couldn't start the sandbox: " + e.getMessage(), 0, false);
        } finally {
            deleteQuietly(box);
        }
    }

    List<String> command(String name, Path box, Language lang) {
        List<String> cmd = new ArrayList<>(List.of(
                docker, "run", "--rm", "--name", name,
                "--network", "none",
                "--memory", MEMORY, "--memory-swap", MEMORY,
                "--cpus", "1",
                "--pids-limit", "64",
                "--read-only",
                "--tmpfs", "/tmp:rw,exec,nosuid,size=64m",
                "--user", "65534:65534",
                "--cap-drop", "ALL",
                "--security-opt", "no-new-privileges",
                "--ulimit", "fsize=16777216:16777216",
                "-e", "HOME=/tmp",
                "-v", box.toAbsolutePath() + ":/box:ro",
                "-w", "/tmp",
                lang.image,
                "sh", "-c", script(lang)));
        return cmd;
    }

    static String script(Language lang) {
        StringBuilder s = new StringBuilder();
        s.append("cp /box/").append(lang.fileName).append(" /tmp/ || exit 99\n");
        if (lang.compile != null) {
            s.append("if ! ").append(lang.compile).append(" 2>/tmp/.ce; then\n")
             .append("  head -c ").append(MAX_STDERR).append(" /tmp/.ce >&2\n")
             .append("  printf '\\n").append(MARKER).append("CE:0\\n' >&2\n")
             .append("  exit 0\n")
             .append("fi\n");
        }
        s.append("s=$(date +%s%N)\n")
         .append("timeout -k 1 ").append(lang.timeLimitSeconds).append(' ').append(lang.run).append(" < /box/input.txt\n")
         .append("c=$?\n")
         .append("e=$(date +%s%N)\n")
         .append("printf '\\n").append(MARKER).append("%s:%s\\n' \"$c\" \"$(( (e - s) / 1000000 ))\" >&2\n");
        return s.toString();
    }

    static Result interpret(Language lang, ProcessRunner.Output out) {
        Matcher m = MARKER_LINE.matcher(out.stderr());
        if (!m.find()) {
            // No marker: docker itself failed (daemon down, image missing) or the script was killed.
            String msg = out.stderr().isBlank() ? "The sandbox exited with code " + out.exitCode() : out.stderr().strip();
            return new Result("SANDBOX_ERROR", out.exitCode(), out.stdout(), msg, 0, out.truncated());
        }
        String stderr = out.stderr().substring(0, m.start());
        long ms = Long.parseLong(m.group(2));
        if ("CE".equals(m.group(1))) {
            return new Result("COMPILE_ERROR", null, "", stderr, 0, out.truncated());
        }
        int code = Integer.parseInt(m.group(1));
        String status = switch (code) {
            case 0 -> "OK";
            case 124 -> "TIME_LIMIT";                                         // timeout's TERM worked
            case 137 -> ms >= lang.timeLimitSeconds * 1000L ? "TIME_LIMIT" : "MEMORY_LIMIT"; // SIGKILL: timeout or OOM
            default -> "RUNTIME_ERROR";
        };
        return new Result(status, code, out.stdout(), stderr, ms, out.truncated());
    }

    private void kill(String name) {
        try {
            runner.run(List.of(docker, "kill", name), Duration.ofSeconds(10), 1024, 1024);
        } catch (IOException ignored) {
            // nothing more we can do; --rm cleans up when it exits
        }
    }

    private static void makeReadable(Path box) throws IOException {
        try {
            Files.setPosixFilePermissions(box, PosixFilePermissions.fromString("rwxr-xr-x"));
            try (Stream<Path> files = Files.list(box)) {
                for (Path f : files.toList()) Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-r--r--"));
            }
        } catch (UnsupportedOperationException ignored) {
            // Windows: Docker Desktop's file sharing handles permissions
        }
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) return;
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // temp dir; the OS cleans it eventually
        }
    }
}
