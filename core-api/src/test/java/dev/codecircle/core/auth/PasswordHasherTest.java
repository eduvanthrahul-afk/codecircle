package dev.codecircle.core.auth;

import dev.codecircle.core.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordHasherTest {

    /** Encodes by running {@code work}, so a test can see and hold the slots. */
    private static PasswordEncoder encoder(Runnable work) {
        return new PasswordEncoder() {
            @Override public String encode(CharSequence raw) { work.run(); return "h:" + raw; }
            @Override public boolean matches(CharSequence raw, String hash) { work.run(); return hash.equals("h:" + raw); }
        };
    }

    @Test
    void neverRunsMoreThanTheLimitAndServesEveryone() throws Exception {
        AtomicInteger running = new AtomicInteger(), peak = new AtomicInteger();
        PasswordHasher hasher = new PasswordHasher(encoder(() -> {
            peak.accumulateAndGet(running.incrementAndGet(), Math::max);
            try { Thread.sleep(5); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            running.decrementAndGet();
        }), 3, Duration.ofSeconds(10));

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> all = new ArrayList<>();
            for (int i = 0; i < 40; i++) all.add(pool.submit(() -> hasher.matches("pw", "h:pw")));
            for (Future<Boolean> f : all) assertThat(f.get()).isTrue();
        }
        assertThat(peak.get()).isLessThanOrEqualTo(3);
    }

    @Test
    void saysBusyInsteadOfWaitingForever() throws Exception {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        PasswordHasher hasher = new PasswordHasher(encoder(() -> {
            started.countDown();
            try { release.await(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
        }), 1, Duration.ofMillis(20));

        Thread holder = Thread.ofVirtual().start(() -> hasher.encode("a"));
        started.await();
        assertThatThrownBy(() -> hasher.encode("b"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("busy"));
        release.countDown();
        holder.join();
        assertThat(hasher.encode("c")).isEqualTo("h:c"); // the slot came back
    }
}
