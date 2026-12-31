package dev.codecircle.judge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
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

    /** One sample test: stdin for the program and the output it should print. */
    public record Test(String input, String expected) {}

    /** status: PASSED, WRONG_ANSWER, RUNTIME_ERROR, TIME_LIMIT, MEMORY_LIMIT. */
    public record TestResult(int index, String status, String stdout, String stderr, long timeMs, boolean truncated) {}

    /**
     * A whole test run. status: OK (all passed), TESTS_FAILED, COMPILE_ERROR or SANDBOX_ERROR;
     * stderr carries the compiler output or the sandbox problem.
     */
    public record TestsResult(String status, String stderr, List<TestResult> tests) {}

    /** Per test, how much of the program's output and stderr comes back. */
    static final int TEST_STDOUT = 8 * 1024, TEST_STDERR = 2 * 1024;
    static final String TEST_MARKER = "@@cct:";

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

    /**
     * Compiles once and runs every test in the same container. Each test's output is captured
     * to a file and reported as one base64 line on stdout, so nothing the program prints can
     * be mistaken for a result.
     */
    public TestsResult runTests(Language lang, String source, List<Test> tests) {
        String name = "cc-run-" + UUID.randomUUID();
        Path box = null;
        try {
            box = Files.createTempDirectory("cc-run-");
            Files.writeString(box.resolve(lang.fileName), source, StandardCharsets.UTF_8);
            for (int i = 0; i < tests.size(); i++) {
                Files.writeString(box.resolve("in_" + i + ".txt"), tests.get(i).input(), StandardCharsets.UTF_8);
            }
            makeReadable(box);

            Duration timeout = wallTimeout.plusSeconds((long) tests.size() * (lang.timeLimitSeconds + 1));
            int maxStdout = tests.size() * (TEST_STDOUT + TEST_STDERR) * 4 / 3 + 4096;
            ProcessRunner.Output out = runner.run(command(name, box, lang, testScript(lang, tests.size())),
                    timeout, maxStdout, MAX_STDERR + 256);
            if (out.timedOut()) {
                kill(name);
                return new TestsResult("SANDBOX_ERROR", "Stopped after " + timeout.toSeconds() + " s.", List.of());
            }
            return interpretTests(lang, tests, out);
        } catch (IOException e) {
            return new TestsResult("SANDBOX_ERROR", "Couldn't start the sandbox: " + e.getMessage(), List.of());
        } finally {
            deleteQuietly(box);
        }
    }

    List<String> command(String name, Path box, Language lang) {
        return command(name, box, lang, script(lang));
    }

    List<String> command(String name, Path box, Language lang, String script) {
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
                "sh", "-c", script));
        return cmd;
    }

    static String script(Language lang) {
        StringBuilder s = new StringBuilder();
        compileStep(s, lang);
        s.append("s=$(date +%s%N)\n")
         .append("timeout -k 1 ").append(lang.timeLimitSeconds).append(' ').append(lang.run).append(" < /box/input.txt 2> /tmp/.e\n")
         .append("c=$?\n")
         .append("e=$(date +%s%N)\n")
         // dash (the images' /bin/sh) can't parse "$(( (e - s) ... ))" inside quotes; compute it first
         .append("t=$(( (e - s) / 1000000 ))\n")
         // Cut stderr here, not while reading it: the marker must stay within what the worker keeps.
         // One byte over the limit tells interpret() that something was cut.
         .append("head -c ").append(MAX_STDERR + 1).append(" /tmp/.e >&2\n")
         .append("printf '\\n").append(MARKER).append("%s:%s\\n' \"$c\" \"$t\" >&2\n");
        return s.toString();
    }

    /** After compiling: per test one stdout line {@code @@cct:i:exit:ms:bytes:<b64 out>:<b64 err>}, then a done marker. */
    static String testScript(Language lang, int tests) {
        StringBuilder s = new StringBuilder();
        compileStep(s, lang);
        for (int i = 0; i < tests; i++) {
            s.append("s=$(date +%s%N)\n")
             .append("timeout -k 1 ").append(lang.timeLimitSeconds).append(' ').append(lang.run)
             .append(" < /box/in_").append(i).append(".txt > /tmp/.o 2> /tmp/.e\n")
             .append("c=$?\n")
             .append("e=$(date +%s%N)\n")
             // dash can't parse $(( )) and $( ) in one word list, so one value per line
             .append("t=$(( (e - s) / 1000000 ))\n")
             .append("n=$(wc -c < /tmp/.o)\n")
             .append("printf '").append(TEST_MARKER).append(i).append(":%s:%s:%s:' \"$c\" \"$t\" \"$n\"\n")
             .append("head -c ").append(TEST_STDOUT).append(" /tmp/.o | base64 | tr -d '\\n'\n")
             .append("printf ':'\n")
             .append("head -c ").append(TEST_STDERR).append(" /tmp/.e | base64 | tr -d '\\n'\n")
             .append("printf '\\n'\n");
        }
        s.append("printf '\\n").append(MARKER).append("0:0\\n' >&2\n");
        return s.toString();
    }

    private static void compileStep(StringBuilder s, Language lang) {
        s.append("cp /box/").append(lang.fileName).append(" /tmp/ || exit 99\n");
        if (lang.compile != null) {
            s.append("if ! ").append(lang.compile).append(" 2>/tmp/.ce; then\n")
             .append("  head -c ").append(MAX_STDERR).append(" /tmp/.ce >&2\n")
             .append("  printf '\\n").append(MARKER).append("CE:0\\n' >&2\n")
             .append("  exit 0\n")
             .append("fi\n");
        }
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
        byte[] err = stderr.getBytes(StandardCharsets.UTF_8);
        boolean cut = err.length > MAX_STDERR;
        if (cut) {
            stderr = new String(err, 0, MAX_STDERR, StandardCharsets.UTF_8);
        }
        return new Result(exitStatus(lang, code, ms), code, out.stdout(), stderr, ms, out.truncated() || cut);
    }

    static String exitStatus(Language lang, int code, long ms) {
        return switch (code) {
            case 0 -> "OK";
            case 124 -> "TIME_LIMIT";                                         // timeout's TERM worked
            case 137 -> ms >= lang.timeLimitSeconds * 1000L ? "TIME_LIMIT" : "MEMORY_LIMIT"; // SIGKILL: timeout or OOM
            default -> "RUNTIME_ERROR";
        };
    }

    static TestsResult interpretTests(Language lang, List<Test> tests, ProcessRunner.Output out) {
        Matcher m = MARKER_LINE.matcher(out.stderr());
        if (!m.find()) {
            String msg = out.stderr().isBlank() ? "The sandbox exited with code " + out.exitCode() : out.stderr().strip();
            return new TestsResult("SANDBOX_ERROR", msg, List.of());
        }
        if ("CE".equals(m.group(1))) {
            return new TestsResult("COMPILE_ERROR", out.stderr().substring(0, m.start()), List.of());
        }
        List<TestResult> results = new ArrayList<>();
        for (String line : out.stdout().split("\n")) {
            if (!line.startsWith(TEST_MARKER)) continue;
            String[] p = line.substring(TEST_MARKER.length()).split(":", -1);
            if (p.length != 6) continue;
            try {
                int i = Integer.parseInt(p[0]), code = Integer.parseInt(p[1]);
                long ms = Long.parseLong(p[2]), bytes = Long.parseLong(p[3].trim());
                if (i < 0 || i >= tests.size()) continue;
                String stdout = decode(p[4]), stderr = decode(p[5]);
                boolean truncated = bytes > TEST_STDOUT;
                String status = exitStatus(lang, code, ms);
                if (status.equals("OK")) {
                    status = !truncated && sameOutput(stdout, tests.get(i).expected()) ? "PASSED" : "WRONG_ANSWER";
                }
                results.add(new TestResult(i, status, stdout, stderr, ms, truncated));
            } catch (IllegalArgumentException e) {
                // a garbled line: that test shows as missing below
            }
        }
        if (results.size() != tests.size()) {
            return new TestsResult("SANDBOX_ERROR", "The sandbox stopped before every test ran.", results);
        }
        boolean allPassed = results.stream().allMatch(r -> r.status().equals("PASSED"));
        return new TestsResult(allPassed ? "OK" : "TESTS_FAILED", "", results);
    }

    /** Codeforces-style comparison: trailing spaces on lines and trailing blank lines don't matter. */
    static boolean sameOutput(String actual, String expected) {
        return normalize(actual).equals(normalize(expected));
    }

    private static String normalize(String s) {
        StringBuilder b = new StringBuilder();
        for (String line : s.replace("\r", "").split("\n", -1)) b.append(line.stripTrailing()).append('\n');
        return b.toString().replaceAll("\n+$", "").replaceAll("^\n+", "");
    }

    private static String decode(String b64) {
        return new String(Base64.getDecoder().decode(b64.trim()), StandardCharsets.UTF_8);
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
