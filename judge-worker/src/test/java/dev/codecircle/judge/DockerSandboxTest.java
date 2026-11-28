package dev.codecircle.judge;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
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
        assertThat(cmd).contains("gcc:14");
        assertThat(cmd.get(cmd.size() - 3)).isEqualTo("sh"); // image, then sh -c <script>
    }

    @Test
    void scriptCompilesThenRunsUnderATimeout() {
        String cpp = DockerSandbox.script(Language.CPP);
        assertThat(cpp).contains("g++ -O2", "timeout -k 1 2 ./main < /box/input.txt", "@@cc:CE:0");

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
}
