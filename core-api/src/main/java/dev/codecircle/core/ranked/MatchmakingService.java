package dev.codecircle.core.ranked;

import dev.codecircle.core.codeforces.link.CfAccount;
import dev.codecircle.core.codeforces.link.CfAccountRepository;
import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.common.RedisLease;
import dev.codecircle.core.ranked.Pairing.Pair;
import dev.codecircle.core.ranked.Pairing.Waiting;
import dev.codecircle.core.room.RoomService;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Ranked queue in Redis: a sorted set of waiting players (score = rating) plus their join
 * times. One instance (Redis lease) pairs players every second, so two instances can never
 * put the same player in two matches.
 */
public class MatchmakingService {

    private static final Logger log = LoggerFactory.getLogger(MatchmakingService.class);

    static final String QUEUE = "mm:queue";
    static final String JOINED = "mm:joined";
    static final String MATCH_PREFIX = "mm:match:";
    static final Duration MATCH_NOTICE_TTL = Duration.ofMinutes(10);

    /** Take both players out of the queue only if both are still in it. */
    private static final DefaultRedisScript<Long> CLAIM = new DefaultRedisScript<>("""
            if redis.call('zscore', KEYS[1], ARGV[1]) and redis.call('zscore', KEYS[1], ARGV[2]) then
              redis.call('zrem', KEYS[1], ARGV[1], ARGV[2])
              redis.call('hdel', KEYS[2], ARGV[1], ARGV[2])
              return 1
            end
            return 0""", Long.class);

    public enum State { IDLE, QUEUED, MATCHED }

    public record Status(State state, String roomCode, long waitedSeconds, int window, long queueSize, int rating) {}

    private final StringRedisTemplate redis;
    private final UserRepository users;
    private final CfAccountRepository cfAccounts;
    private final RoomService rooms;
    private final RedisLease lease;
    private final Clock clock;

    public MatchmakingService(StringRedisTemplate redis, UserRepository users, CfAccountRepository cfAccounts,
                              RoomService rooms, Clock clock) {
        this.redis = redis;
        this.users = users;
        this.cfAccounts = cfAccounts;
        this.rooms = rooms;
        this.clock = clock;
        this.lease = new RedisLease(redis, "lock:matchmaker", Duration.ofSeconds(10));
    }

    public Status join(UUID userId) {
        if (!cfAccounts.existsById(userId)) {
            throw new ApiException(HttpStatus.CONFLICT, "handles_missing", "Link your Codeforces handle before playing ranked");
        }
        Status current = status(userId);
        if (current.state() != State.IDLE) {
            return current;
        }
        User user = users.findById(userId).orElseThrow();
        redis.opsForHash().putIfAbsent(JOINED, userId.toString(), String.valueOf(clock.millis()));
        redis.opsForZSet().add(QUEUE, userId.toString(), user.getRating());
        return status(userId);
    }

    public void leave(UUID userId) {
        redis.opsForZSet().remove(QUEUE, userId.toString());
        redis.opsForHash().delete(JOINED, userId.toString());
    }

    public Status status(UUID userId) {
        String id = userId.toString();
        Long size = redis.opsForZSet().zCard(QUEUE);
        long queueSize = size == null ? 0 : size;
        String matched = redis.opsForValue().get(MATCH_PREFIX + id);
        if (matched != null) {
            return new Status(State.MATCHED, matched, 0, 0, queueSize, 0);
        }
        Double rating = redis.opsForZSet().score(QUEUE, id);
        if (rating == null) {
            return new Status(State.IDLE, null, 0, 0, queueSize, 0);
        }
        Object joined = redis.opsForHash().get(JOINED, id);
        long waited = joined == null ? 0 : (clock.millis() - Long.parseLong(joined.toString())) / 1000;
        return new Status(State.QUEUED, null, waited, Pairing.window(waited), queueSize, rating.intValue());
    }

    /** The client has seen its match; clear the notice so the next queue starts fresh. */
    public void acknowledge(UUID userId) {
        redis.delete(MATCH_PREFIX + userId);
    }

    /** One matchmaking round. Returns how many matches were created. */
    public int matchOnce() {
        if (!lease.hold()) return 0;
        Set<TypedTuple<String>> queued = redis.opsForZSet().rangeWithScores(QUEUE, 0, -1);
        if (queued == null || queued.size() < 2) return 0;
        Map<Object, Object> joined = redis.opsForHash().entries(JOINED);
        long now = clock.millis();

        List<Waiting> waiting = new ArrayList<>();
        for (TypedTuple<String> t : queued) {
            Object at = joined.get(t.getValue());
            long waited = at == null ? 0 : (now - Long.parseLong(at.toString())) / 1000;
            waiting.add(new Waiting(UUID.fromString(t.getValue()), t.getScore().intValue(), waited));
        }

        int created = 0;
        for (Pair pair : Pairing.pair(waiting)) {
            String a = pair.a().userId().toString(), b = pair.b().userId().toString();
            Long claimed = redis.execute(CLAIM, List.of(QUEUE, JOINED), a, b);
            if (claimed == null || claimed != 1L) continue; // someone left the queue meanwhile
            int[] range = problemRange(pair.a().userId(), pair.b().userId(), pair.a().rating(), pair.b().rating());
            try {
                RoomService.RoomView room = rooms.createRankedBattle(pair.a().userId(), pair.b().userId(), range[0], range[1]);
                redis.opsForValue().set(MATCH_PREFIX + a, room.code(), MATCH_NOTICE_TTL);
                redis.opsForValue().set(MATCH_PREFIX + b, room.code(), MATCH_NOTICE_TTL);
                created++;
            } catch (RuntimeException e) {
                log.warn("Couldn't start a ranked match for {} vs {}; requeueing: {}", a, b, e.getMessage());
                requeue(pair.a(), joined.get(a));
                requeue(pair.b(), joined.get(b));
            }
        }
        return created;
    }

    private void requeue(Waiting w, Object joinedAt) {
        String id = w.userId().toString();
        redis.opsForHash().put(JOINED, id, joinedAt == null ? String.valueOf(clock.millis()) : joinedAt.toString());
        redis.opsForZSet().add(QUEUE, id, w.rating());
    }

    /**
     * Problem difficulty: around the players' Codeforces ratings when both have one,
     * otherwise around their CodeCircle ratings. ±100 around the rounded middle.
     */
    public int[] problemRange(UUID a, UUID b, int ratingA, int ratingB) {
        Optional<Integer> cfA = cfAccounts.findById(a).map(CfAccount::getCfRating);
        Optional<Integer> cfB = cfAccounts.findById(b).map(CfAccount::getCfRating);
        int middle = cfA.isPresent() && cfB.isPresent() ? (cfA.get() + cfB.get()) / 2 : (ratingA + ratingB) / 2;
        return range(middle);
    }

    static int[] range(int middle) {
        int center = Math.round(middle / 100f) * 100;
        center = Math.max(900, Math.min(3400, center));
        return new int[] {center - 100, center + 100};
    }
}
