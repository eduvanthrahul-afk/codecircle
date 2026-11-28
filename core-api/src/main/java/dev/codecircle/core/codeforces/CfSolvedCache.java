package dev.codecircle.core.codeforces;

import dev.codecircle.core.codeforces.CfModels.CfSubmission;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which problems a handle has already solved, so rooms can avoid them.
 * The full history is one heavy API call, so it's cached in a Redis set for a few hours.
 */
@Component
public class CfSolvedCache {

    static final Duration TTL = Duration.ofHours(6);
    /** Fetch at most this many past submissions; enough for nearly every user. */
    static final int HISTORY_LIMIT = 10_000;
    /** Stored in every set so "solved nothing" is distinguishable from "not cached". */
    static final String MARKER = "_";

    private final CodeforcesClient codeforces;
    private final StringRedisTemplate redis;

    public CfSolvedCache(CodeforcesClient codeforces, StringRedisTemplate redis) {
        this.codeforces = codeforces;
        this.redis = redis;
    }

    /** Problem keys like "4A" that the handle has an accepted submission for. */
    public Set<String> solved(String handle) {
        String key = "cf:solved:" + handle.toLowerCase();
        Set<String> cached = redis.opsForSet().members(key);
        if (cached != null && !cached.isEmpty()) {
            Set<String> result = new HashSet<>(cached);
            result.remove(MARKER);
            return result;
        }
        Set<String> solved = solvedFrom(codeforces.userStatus(handle, HISTORY_LIMIT));
        Set<String> toStore = new HashSet<>(solved);
        toStore.add(MARKER);
        redis.opsForSet().add(key, toStore.toArray(String[]::new));
        redis.expire(key, TTL);
        return solved;
    }

    static Set<String> solvedFrom(List<CfSubmission> submissions) {
        Set<String> solved = new HashSet<>();
        for (CfSubmission s : submissions) {
            if ("OK".equals(s.verdict()) && s.problem() != null && s.problem().contestId() != null) {
                solved.add(s.problem().key());
            }
        }
        return solved;
    }
}
