package dev.codecircle.judge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Runs a host process with a wall-clock timeout and capped output. Swappable for tests. */
public interface ProcessRunner {

    record Output(int exitCode, String stdout, String stderr, boolean timedOut, boolean truncated) {}

    Output run(List<String> command, Duration timeout, int maxStdout, int maxStderr) throws IOException;

    /** The real thing: ProcessBuilder, both streams drained on virtual threads. */
    class Host implements ProcessRunner {
        @Override
        public Output run(List<String> command, Duration timeout, int maxStdout, int maxStderr) throws IOException {
            Process p = new ProcessBuilder(command).redirectInput(ProcessBuilder.Redirect.from(nullFile())).start();
            Capped out = new Capped(maxStdout), err = new Capped(maxStderr);
            Thread to = Thread.ofVirtual().start(() -> out.drain(p.getInputStream()));
            Thread te = Thread.ofVirtual().start(() -> err.drain(p.getErrorStream()));
            boolean finished;
            try {
                finished = p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
                if (!finished) {
                    p.destroyForcibly();
                    p.waitFor(5, TimeUnit.SECONDS);
                }
                to.join(2000);
                te.join(2000);
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
            return new Output(finished ? p.exitValue() : -1, out.text(), err.text(), !finished,
                    out.truncated || err.truncated);
        }

        private static java.io.File nullFile() {
            return new java.io.File(System.getProperty("os.name").startsWith("Windows") ? "NUL" : "/dev/null");
        }
    }

    /** Keeps the first {@code max} bytes and discards the rest, so a flood of output can't eat memory. */
    final class Capped {
        private final int max;
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        volatile boolean truncated;

        Capped(int max) { this.max = max; }

        void drain(InputStream in) {
            byte[] chunk = new byte[8192];
            try (in) {
                int n;
                while ((n = in.read(chunk)) != -1) {
                    int room = max - buf.size();
                    if (room > 0) buf.write(chunk, 0, Math.min(room, n));
                    if (n > room) truncated = true;
                }
            } catch (IOException ignored) {
                // process went away
            }
        }

        String text() { return buf.toString(StandardCharsets.UTF_8); }
    }
}
