package dev.codecircle.core.battle;

import dev.codecircle.core.battle.BattleEvents.VerdictDetected;
import dev.codecircle.core.battle.CfWatchStore.Watch;
import dev.codecircle.core.codeforces.CfModels.CfMember;
import dev.codecircle.core.codeforces.CfModels.CfSubmission;
import dev.codecircle.core.codeforces.CodeforcesClient;
import dev.codecircle.core.codeforces.CodeforcesException;
import dev.codecircle.core.events.KafkaEvents;
import dev.codecircle.core.events.Topics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Detects verdicts for every player in every live battle with one API call per cycle:
 * {@code problemset.recentStatus} returns the latest 1000 submissions on all of Codeforces,
 * and we keep the ones that match a watch.
 *
 * <p>Only the instance holding the Redis leader lease polls, so adding core-api instances
 * never multiplies the request rate. The poll interval is longer than the rate-limit slot,
 * which leaves slots for solve-history lookups and handle linking.
 */
@Component
public class CfVerdictPoller {

    private static final Logger log = LoggerFactory.getLogger(CfVerdictPoller.class);

    static final String LEADER_KEY = "lock:cf-poller";
    static final Duration LEASE = Duration.ofSeconds(15);
    static final int WINDOW = 1000;
    static final Duration SEEN_TTL = Duration.ofHours(3);

    private final CodeforcesClient codeforces;
    private final CfWatchStore watches;
    private final KafkaEvents events;
    private final StringRedisTemplate redis;
    private final Clock clock = Clock.systemUTC();
    private final String instanceId = UUID.randomUUID().toString();

    public CfVerdictPoller(CodeforcesClient codeforces, CfWatchStore watches, KafkaEvents events,
                           StringRedisTemplate redis) {
        this.codeforces = codeforces;
        this.watches = watches;
        this.events = events;
        this.redis = redis;
    }

    @Scheduled(fixedDelayString = "${codecircle.codeforces.poll-interval}")
    public void poll() {
        if (!holdLease()) {
            return;
        }
        Map<String, Watch> live = watches.all(clock.instant());
        if (live.isEmpty()) {
            return; // nobody is battling; don't spend the Codeforces budget
        }
        List<CfSubmission> recent;
        try {
            recent = codeforces.recentStatus(WINDOW);
        } catch (CodeforcesException e) {
            log.warn("recentStatus failed; retrying next cycle: {}", e.getMessage());
            return;
        }
        for (VerdictDetected v : match(recent, live)) {
            String seenKey = "cf:seen:" + v.submissionId();
            if (Boolean.TRUE.equals(redis.hasKey(seenKey))) {
                continue;
            }
            // Mark as seen only after Kafka has it. A crash in between means a duplicate,
            // which the consumer ignores, never a lost verdict.
            events.send(Topics.CF_VERDICT_DETECTED, v.roomId(), v)
                    .thenRun(() -> redis.opsForValue().set(seenKey, "1", SEEN_TTL));
        }
    }

    /**
     * Watched submissions with a final verdict, oldest first, so that when two players are
     * Accepted in the same cycle the earlier one is processed (and wins) first.
     */
    static List<VerdictDetected> match(List<CfSubmission> newestFirst, Map<String, Watch> live) {
        List<VerdictDetected> out = new ArrayList<>();
        for (int i = newestFirst.size() - 1; i >= 0; i--) {
            CfSubmission s = newestFirst.get(i);
            if (s.verdict() == null || "TESTING".equals(s.verdict())
                    || s.problem() == null || s.problem().contestId() == null
                    || s.author() == null || s.author().members() == null) {
                continue; // still judging (seen again next cycle), or not a problem we track
            }
            Instant at = Instant.ofEpochSecond(s.creationTimeSeconds());
            for (CfMember m : s.author().members()) {
                Watch w = live.get(CfWatchStore.field(s.problem().key(), m.handle()));
                if (w != null && !at.isBefore(w.startedAt()) && !at.isAfter(w.endsAt())) {
                    int passed = s.passedTestCount() == null ? 0 : s.passedTestCount();
                    out.add(new VerdictDetected(s.id(), w.roomId(), m.handle(), s.verdict(), passed, at));
                    break;
                }
            }
        }
        return out;
    }

    /** Take the lease, or renew it if we already hold it. */
    private boolean holdLease() {
        if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(LEADER_KEY, instanceId, LEASE))) {
            return true;
        }
        if (instanceId.equals(redis.opsForValue().get(LEADER_KEY))) {
            redis.expire(LEADER_KEY, LEASE);
            return true;
        }
        return false;
    }
}
