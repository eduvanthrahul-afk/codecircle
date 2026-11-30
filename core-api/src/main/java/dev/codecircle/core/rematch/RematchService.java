package dev.codecircle.core.rematch;

import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.ranked.MatchmakingService;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomCodes;
import dev.codecircle.core.room.RoomEvents;
import dev.codecircle.core.room.RoomEvents.RoomEvent;
import dev.codecircle.core.room.RoomMember;
import dev.codecircle.core.room.RoomMemberRepository;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.room.RoomService;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * "Run it back" after a battle.
 *
 * <p>Friend battle: the first player to ask creates one new room with the same settings, and
 * everyone else who asks lands in that same room, so the group doesn't split into several.
 *
 * <p>Ranked: both players must ask. The second vote starts a new ranked match between them
 * right away. A pair can only rematch a few times a day, so ratings can't be farmed.
 */
@Service
public class RematchService {

    private static final Logger log = LoggerFactory.getLogger(RematchService.class);

    static final String DONE = "rematch:";
    static final String VOTES = "rematch:votes:";
    static final String PENDING = "pending";
    static final Duration DONE_TTL = Duration.ofMinutes(30);
    static final Duration VOTE_TTL = Duration.ofMinutes(5);
    static final int RANKED_REMATCHES_PER_DAY = 3;

    /** roomCode: the rematch room once it exists; votes: who asked (ranked only). */
    public record Status(String roomCode, List<UUID> votes) {}

    private final StringRedisTemplate redis;
    private final RoomRepository rooms;
    private final RoomMemberRepository members;
    private final UserRepository users;
    private final RoomService roomService;
    private final MatchmakingService matchmaking;
    private final RoomEvents events;

    public RematchService(StringRedisTemplate redis, RoomRepository rooms, RoomMemberRepository members,
                          UserRepository users, RoomService roomService, MatchmakingService matchmaking,
                          RoomEvents events) {
        this.redis = redis;
        this.rooms = rooms;
        this.members = members;
        this.users = users;
        this.roomService = roomService;
        this.matchmaking = matchmaking;
        this.events = events;
    }

    public Status status(String code) {
        String normalized = RoomCodes.normalize(code);
        String done = redis.opsForValue().get(DONE + normalized);
        return new Status(PENDING.equals(done) ? null : done, votes(normalized));
    }

    public Status request(UUID userId, String code) {
        String normalized = RoomCodes.normalize(code);
        Room room = rooms.findByCode(normalized)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "room_not_found", "No room with that code"));
        if (room.getKind() != Room.Kind.BATTLE || room.getStatus() != Room.Status.FINISHED) {
            throw new ApiException(HttpStatus.CONFLICT, "not_finished", "Rematches start after a battle ends");
        }
        List<UUID> players = members.findByKeyRoomIdOrderByJoinedAt(room.getId()).stream()
                .map(RoomMember::getUserId).toList();
        if (!players.contains(userId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "not_a_member", "Only players of this battle can rematch");
        }
        return room.isRanked() ? ranked(userId, room, players) : friendly(userId, room);
    }

    private Status friendly(UUID userId, Room room) {
        String key = DONE + room.getCode();
        String next = redis.opsForValue().get(key);
        if (next == null && Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, PENDING, Duration.ofSeconds(30)))) {
            try {
                RoomService.RoomView created = roomService.create(userId, new RoomService.BattleOptions(
                        room.getMinRating(), room.getMaxRating(), room.getDurationMinutes(), room.getTags(),
                        room.getProblemCount(), room.isAllowSpectators()));
                next = created.code();
                redis.opsForValue().set(key, next, DONE_TTL);
                announce(room, next, userId);
            } catch (RuntimeException e) {
                redis.delete(key);
                throw e;
            }
        } else {
            next = awaitCode(key);
        }
        roomService.join(userId, next); // harmless for whoever created it
        return new Status(next, List.of());
    }

    private Status ranked(UUID userId, Room room, List<UUID> players) {
        String doneKey = DONE + room.getCode();
        String existing = redis.opsForValue().get(doneKey);
        if (existing != null && !PENDING.equals(existing)) {
            return new Status(existing, votes(room.getCode()));
        }
        if (players.size() != 2) {
            throw new ApiException(HttpStatus.CONFLICT, "not_1v1", "This ranked match didn't have two players");
        }
        String votesKey = VOTES + room.getCode();
        redis.opsForSet().add(votesKey, userId.toString());
        redis.expire(votesKey, VOTE_TTL);
        List<UUID> votes = votes(room.getCode());
        if (!votes.containsAll(players)) {
            publish(room, "rematch_vote", Map.of("votes", votes));
            return new Status(null, votes);
        }
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(doneKey, PENDING, Duration.ofSeconds(60)))) {
            return new Status(awaitCode(doneKey), votes);
        }
        try {
            checkPairLimit(players.get(0), players.get(1));
            players.forEach(matchmaking::leave); // a rematch replaces any queue they joined meanwhile
            Map<UUID, User> byId = users.findAllById(players).stream()
                    .collect(java.util.stream.Collectors.toMap(User::getId, u -> u));
            int[] range = matchmaking.problemRange(players.get(0), players.get(1),
                    byId.get(players.get(0)).getRating(), byId.get(players.get(1)).getRating());
            RoomService.RoomView created = roomService.createRankedBattle(players.get(0), players.get(1), range[0], range[1]);
            redis.opsForValue().set(doneKey, created.code(), DONE_TTL);
            announce(room, created.code(), userId);
            return new Status(created.code(), votes);
        } catch (RuntimeException e) {
            redis.delete(doneKey);
            redis.delete(votesKey); // start the vote over rather than leave one side stuck
            throw e;
        }
    }

    private void checkPairLimit(UUID a, UUID b) {
        String pair = a.compareTo(b) < 0 ? a + ":" + b : b + ":" + a;
        String key = "rematch:pair:" + pair;
        Long n = redis.opsForValue().increment(key);
        if (n != null && n == 1) redis.expire(key, Duration.ofDays(1));
        if (n != null && n > RANKED_REMATCHES_PER_DAY) {
            throw new ApiException(HttpStatus.CONFLICT, "rematch_limit",
                    "You two have rematched enough for today. Queue up to play someone new.");
        }
    }

    /** Another request is creating the room right now; wait a moment for its code. */
    private String awaitCode(String key) {
        for (int i = 0; i < 50; i++) {
            String v = redis.opsForValue().get(key);
            if (v == null) break;
            if (!PENDING.equals(v)) return v;
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new ApiException(HttpStatus.CONFLICT, "rematch_busy", "The rematch is still being set up. Try again.");
    }

    private List<UUID> votes(String code) {
        Set<String> raw = redis.opsForSet().members(VOTES + code);
        return raw == null ? List.of() : raw.stream().map(UUID::fromString).sorted().toList();
    }

    private void announce(Room old, String newCode, UUID by) {
        String name = users.findById(by).map(User::getUsername).orElse("Someone");
        publish(old, "rematch", Map.of("roomCode", newCode, "by", name));
    }

    private void publish(Room room, String type, Object detail) {
        try {
            events.publish(room.getCode(), new RoomEvent(type, roomService.toView(room), detail));
        } catch (RuntimeException e) {
            log.warn("Couldn't publish {} for room {}", type, room.getCode(), e);
        }
    }
}
