package dev.codecircle.judge;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DockerSandboxTest {

    private static ProcessRunner.Output out(int exit, String stdout, String stderr) {
        return new ProcessRunner.Output(exit, stdout, stderr, false, false);
    }

    // ---- the docker command

    @Test
    void containerIsLockedDown() {
        DockerSandbox sandbox = new DockerSandbox(null, "docker", Duration.ofSeconds(30));
        List<String> cmd = sandbox.command("cc-run-x", Path.of("/tmp/box"), Language.CPP);
        String joined = String.join(" ", cmd);

        assertThat(joined).contains("--network none", "--memory 256m", "--memory-swap 256m", "--pids-limit 64",
                "--read-only", "--cap-drop ALL", "--security-opt no-new-privileges", "--user 65534:65534", "--rm");
        assertThat(cmd).contains(Path.of("/tmp/box").toAbsolutePath() + ":/box:ro");
        assertThat(cmd).contains("codecircle-judge-cpp:14");
        assertThat(cmd.get(cmd.size() - 3)).isEqualTo("sh"); // image, then sh -c <script>
    }

    @Test
    void scriptCompilesThenRunsUnderATimeout() {
        String cpp = DockerSandbox.script(Language.CPP);
        assertThat(cpp).contains("g++ -O2", "timeout -k 1 2 ./main < /box/input.txt 2> /tmp/.e", "@@cc:CE:0");

        String py = DockerSandbox.script(Language.PYTHON);
        assertThat(py).doesNotContain("@@cc:CE").contains("timeout -k 1 4 python3 main.py");
    }

    // ---- reading the result

    @Test
    void okRunStripsTheMarker() {
        var r = DockerSandbox.interpret(Language.CPP, out(0, "3\n", "debug line\n@@cc:0:12\n"));
        assertThat(r.status()).isEqualTo("OK");
        assertThat(r.stdout()).isEqualTo("3\n");
        assertThat(r.stderr()).isEqualTo("debug line");
        assertThat(r.timeMs()).isEqualTo(12);
    }

    @Test
    void aFloodOfStderrIsCutInsteadOfHidingTheResult() {
        // The script cuts stderr before printing the marker, so the marker always fits.
        assertThat(DockerSandbox.script(Language.PYTHON)).contains("head -c " + (DockerSandbox.MAX_STDERR + 1) + " /tmp/.e >&2");

        var r = DockerSandbox.interpret(Language.PYTHON, out(0, "ok\n", "x".repeat(DockerSandbox.MAX_STDERR + 1) + "\n@@cc:0:12\n"));
        assertThat(r.status()).isEqualTo("OK");
        assertThat(r.stdout()).isEqualTo("ok\n");
        assertThat(r.stderr()).hasSize(DockerSandbox.MAX_STDERR);
        assertThat(r.truncated()).isTrue();
    }

    @Test
    void compileErrorKeepsTheCompilerOutput() {
        var r = DockerSandbox.interpret(Language.CPP, out(0, "", "main.cpp:1:1: error: x\n@@cc:CE:0\n"));
        assertThat(r.status()).isEqualTo("COMPILE_ERROR");
        assertThat(r.stderr()).contains("error: x");
    }

    @Test
    void exitCodesMapToVerdicts() {
        assertThat(DockerSandbox.interpret(Language.CPP, out(0, "", "\n@@cc:124:2003\n")).status()).isEqualTo("TIME_LIMIT");
        assertThat(DockerSandbox.interpret(Language.CPP, out(0, "", "\n@@cc:137:3001\n")).status()).isEqualTo("TIME_LIMIT");
        assertThat(DockerSandbox.interpret(Language.CPP, out(0, "", "\n@@cc:137:150\n")).status()).isEqualTo("MEMORY_LIMIT");
        assertThat(DockerSandbox.interpret(Language.CPP, out(0, "", "Segmentation fault\n@@cc:139:5\n")).status()).isEqualTo("RUNTIME_ERROR");
        assertThat(DockerSandbox.interpret(Language.PYTHON, out(0, "", "Traceback...\n@@cc:1:40\n")).exitCode()).isEqualTo(1);
    }

    @Test
    void missingMarkerMeansTheSandboxItselfFailed() {
        var r = DockerSandbox.interpret(Language.CPP, out(125, "", "docker: Cannot connect to the Docker daemon"));
        assertThat(r.status()).isEqualTo("SANDBOX_ERROR");
        assertThat(r.stderr()).contains("Docker daemon");
    }

    @Test
    void programCantFakeTheMarkerMidOutput() {
        // Only the final line counts; a marker printed earlier by the program is ordinary output.
        var r = DockerSandbox.interpret(Language.CPP, out(0, "", "@@cc:0:1\nreal error\n@@cc:139:7\n"));
        assertThat(r.status()).isEqualTo("RUNTIME_ERROR");
    }

    // ---- the whole run with a fake process

    @Test
    void wallTimeoutKillsTheContainerAndReportsTimeLimit() {
        List<List<String>> calls = new ArrayList<>();
        ProcessRunner fake = (cmd, timeout, a, b) -> {
            calls.add(cmd);
            return cmd.get(1).equals("kill") ? out(0, "", "") : new ProcessRunner.Output(-1, "partial", "", true, false);
        };
        var r = new DockerSandbox(fake, "docker", Duration.ofSeconds(30)).run(Language.PYTHON, "while True: pass", "");

        assertThat(r.status()).isEqualTo("TIME_LIMIT");
        assertThat(calls).hasSize(2);
        assertThat(calls.get(1).subList(0, 2)).containsExactly("docker", "kill");
        assertThat(calls.get(1).get(2)).isEqualTo(calls.get(0).get(4)); // same container name
    }

    @Test
    void sourceAndInputAreMountedAndCleanedUp() {
        List<Path> boxes = new ArrayList<>();
        ProcessRunner fake = (cmd, timeout, a, b) -> {
            String mount = cmd.get(cmd.indexOf("-v") + 1);
            Path box = Path.of(mount.substring(0, mount.lastIndexOf(":/box:ro")));
            boxes.add(box);
            assertThat(Files.readString(box.resolve("Main.java"))).isEqualTo("class Main {}");
            assertThat(Files.readString(box.resolve("input.txt"))).isEqualTo("5");
            return out(0, "ok", "\n@@cc:0:80\n");
        };
        var r = new DockerSandbox(fake, "docker", Duration.ofSeconds(30)).run(Language.JAVA, "class Main {}", "5");

        assertThat(r.status()).isEqualTo("OK");
        assertThat(Files.exists(boxes.getFirst())).isFalse();
    }

    // ---- sample tests

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String testLine(int i, int exit, int ms, String stdout, String stderr) {
        return DockerSandbox.TEST_MARKER + i + ":" + exit + ":" + ms + ":" + stdout.length() + ":" + b64(stdout) + ":" + b64(stderr) + "\n";
    }

    private static final List<DockerSandbox.Test> TWO = List.of(
            new DockerSandbox.Test("1 2\n", "3\n"), new DockerSandbox.Test("5 5\n", "10\n"));

    @Test
    void scriptsAvoidQuotedArithmeticThatDashCannotParse() {
        // "$(( (e - s) / 1000000 ))" is a syntax error in dash, the /bin/sh of the language images.
        for (Language l : Language.values()) {
            assertThat(DockerSandbox.script(l)).doesNotContain("\"$((");
            assertThat(DockerSandbox.testScript(l, 2)).doesNotContain("\"$((");
        }
    }

    @Test
    void testScriptCompilesOnceAndRunsEveryTestWithItsOwnInput() {
        String s = DockerSandbox.testScript(Language.CPP, 2);
        assertThat(s.split("g\\+\\+ -O2", -1)).hasSize(2); // one compile
        assertThat(s).contains("./main < /box/in_0.txt > /tmp/.o", "./main < /box/in_1.txt > /tmp/.o",
                "@@cct:0:", "@@cct:1:", "base64", "@@cc:0:0");
    }

    @Test
    void testsPassOnMatchingOutputIgnoringTrailingWhitespace() {
        String stdout = "junk the program can't fake\n" + testLine(0, 0, 5, "3  \n\n", "") + testLine(1, 0, 7, "11\n", "dbg");
        var r = DockerSandbox.interpretTests(Language.CPP, TWO, out(0, stdout, "\n@@cc:0:0\n"));

        assertThat(r.status()).isEqualTo("TESTS_FAILED");
        assertThat(r.tests()).extracting(DockerSandbox.TestResult::status).containsExactly("PASSED", "WRONG_ANSWER");
        assertThat(r.tests().get(1).stdout()).isEqualTo("11\n");
        assertThat(r.tests().get(1).stderr()).isEqualTo("dbg");
    }

    @Test
    void allPassingIsOkAndCrashesKeepTheirOwnStatus() {
        var ok = DockerSandbox.interpretTests(Language.CPP, TWO,
                out(0, testLine(0, 0, 5, "3\n", "") + testLine(1, 0, 5, "10", ""), "@@cc:0:0\n"));
        assertThat(ok.status()).isEqualTo("OK");

        var crash = DockerSandbox.interpretTests(Language.CPP, TWO,
                out(0, testLine(0, 139, 5, "", "segfault") + testLine(1, 124, 2000, "", ""), "@@cc:0:0\n"));
        assertThat(crash.tests()).extracting(DockerSandbox.TestResult::status).containsExactly("RUNTIME_ERROR", "TIME_LIMIT");
    }

    @Test
    void compileErrorAndMissingResultsAreReported() {
        var ce = DockerSandbox.interpretTests(Language.CPP, TWO, out(0, "", "main.cpp: error: x\n@@cc:CE:0\n"));
        assertThat(ce.status()).isEqualTo("COMPILE_ERROR");
        assertThat(ce.stderr()).contains("error: x");

        var cut = DockerSandbox.interpretTests(Language.CPP, TWO, out(0, testLine(0, 0, 5, "3\n", ""), "@@cc:0:0\n"));
        assertThat(cut.status()).isEqualTo("SANDBOX_ERROR");

        var noMarker = DockerSandbox.interpretTests(Language.CPP, TWO, out(125, "", "docker: daemon down"));
        assertThat(noMarker.status()).isEqualTo("SANDBOX_ERROR");
    }

    @Test
    void testInputsAreMountedAndTheTimeoutCoversEveryTest() {
        List<Duration> timeouts = new ArrayList<>();
        ProcessRunner fake = (cmd, timeout, a, b) -> {
            timeouts.add(timeout);
            String mount = cmd.get(cmd.indexOf("-v") + 1);
            Path box = Path.of(mount.substring(0, mount.lastIndexOf(":/box:ro")));
            assertThat(Files.readString(box.resolve("in_1.txt"))).isEqualTo("5 5\n");
            return out(0, testLine(0, 0, 1, "3\n", "") + testLine(1, 0, 1, "10\n", ""), "@@cc:0:0\n");
        };
        var r = new DockerSandbox(fake, "docker", Duration.ofSeconds(30)).runTests(Language.PYTHON, "print(1)", TWO);

        assertThat(r.status()).isEqualTo("OK");
        assertThat(timeouts.getFirst()).isEqualTo(Duration.ofSeconds(30 + 2 * 5));
    }
}
