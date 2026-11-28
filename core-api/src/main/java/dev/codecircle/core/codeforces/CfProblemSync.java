package dev.codecircle.core.codeforces;

import dev.codecircle.core.codeforces.CfModels.CfProblem;
import dev.codecircle.core.codeforces.CfModels.CfProblemStatistics;
import dev.codecircle.core.codeforces.CfModels.CfProblemset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Array;
import java.sql.Connection;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Keeps {@code cf_problems} in sync with Codeforces. With several core-api instances
 * running, only the one holding the Redis lock does the sync.
 */
@Component
public class CfProblemSync {

    private static final Logger log = LoggerFactory.getLogger(CfProblemSync.class);
    static final String LOCK_KEY = "lock:cf-problem-sync";

    private final CodeforcesClient codeforces;
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;

    public CfProblemSync(CodeforcesClient codeforces, JdbcTemplate jdbc, StringRedisTemplate redis) {
        this.codeforces = codeforces;
        this.jdbc = jdbc;
        this.redis = redis;
    }

    /** On first boot the table is empty; fill it right away instead of waiting for the schedule. */
    @EventListener(ApplicationReadyEvent.class)
    public void syncIfEmpty() {
        Integer count = jdbc.queryForObject("select count(*) from cf_problems", Integer.class);
        if (count != null && count == 0) {
            Thread.ofVirtual().name("cf-problem-sync-initial").start(this::syncWithLock);
        }
    }

    @Scheduled(cron = "${codecircle.codeforces.problem-sync-cron}")
    public void scheduledSync() {
        syncWithLock();
    }

    void syncWithLock() {
        String owner = UUID.randomUUID().toString();
        Boolean locked = redis.opsForValue().setIfAbsent(LOCK_KEY, owner, Duration.ofMinutes(10));
        if (!Boolean.TRUE.equals(locked)) {
            log.debug("Another instance is syncing the problem set");
            return;
        }
        try {
            int n = sync();
            log.info("Synced {} Codeforces problems", n);
        } catch (RuntimeException e) {
            log.warn("Codeforces problem sync failed; keeping the existing copy", e);
        } finally {
            // Only release the lock if we still own it (it may have expired and been taken).
            if (owner.equals(redis.opsForValue().get(LOCK_KEY))) {
                redis.delete(LOCK_KEY);
            }
        }
    }

    int sync() {
        CfProblemset set = codeforces.problemset();
        Map<String, Integer> solved = new HashMap<>();
        for (CfProblemStatistics s : set.problemStatistics()) {
            solved.put(s.contestId() + s.index(), s.solvedCount());
        }
        List<CfProblem> problems = set.problems().stream()
                .filter(p -> p.contestId() != null && p.index() != null && p.name() != null)
                .toList();

        String sql = """
                insert into cf_problems (contest_id, problem_index, name, rating, tags, solved_count, updated_at)
                values (?, ?, ?, ?, ?, ?, now())
                on conflict (contest_id, problem_index) do update set
                    name = excluded.name, rating = excluded.rating, tags = excluded.tags,
                    solved_count = excluded.solved_count, updated_at = now()
                """;
        jdbc.batchUpdate(sql, problems, 1000, (ps, p) -> {
            Connection conn = ps.getConnection();
            Array tags = conn.createArrayOf("text", (p.tags() == null ? List.<String>of() : p.tags()).toArray());
            ps.setInt(1, p.contestId());
            ps.setString(2, p.index());
            ps.setString(3, p.name());
            if (p.rating() == null) ps.setNull(4, java.sql.Types.INTEGER); else ps.setInt(4, p.rating());
            ps.setArray(5, tags);
            ps.setInt(6, solved.getOrDefault(p.key(), 0));
        });
        return problems.size();
    }
}
