package dev.codecircle.core.social;

import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomCodes;
import dev.codecircle.core.room.RoomMember;
import dev.codecircle.core.room.RoomMemberRepository;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Room invites between friends. They live in Redis for a few minutes (one hash per invitee,
 * field = room code), and reach the invitee with their next presence heartbeat.
 */
@Service
public class InviteService {

    static final Duration LIFETIME = Duration.ofMinutes(10);
    static final int INVITES_PER_MINUTE = 20;
    static final String PREFIX = "invites:";

    public record Invite(String roomCode, Room.Kind kind, UUID fromId, String fromUsername, Instant sentAt) {}

    private final StringRedisTemplate redis;
    private final RoomRepository rooms;
    private final RoomMemberRepository members;
    private final UserRepository users;
    private final FriendService friends;
    private final Clock clock;

    @Autowired
    public InviteService(StringRedisTemplate redis, RoomRepository rooms, RoomMemberRepository members,
                         UserRepository users, FriendService friends) {
        this(redis, rooms, members, users, friends, Clock.systemUTC());
    }

    InviteService(StringRedisTemplate redis, RoomRepository rooms, RoomMemberRepository members,
                  UserRepository users, FriendService friends, Clock clock) {
        this.redis = redis;
        this.rooms = rooms;
        this.members = members;
        this.users = users;
        this.friends = friends;
        this.clock = clock;
    }

    public void invite(UUID from, String code, UUID to) {
        String normalized = RoomCodes.normalize(code);
        Room room = rooms.findByCode(normalized)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "room_not_found", "No room with that code"));
        if (!members.existsById(new RoomMember.Key(room.getId(), from))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "not_a_member", "Join the room before inviting people");
        }
        if (!joinable(room)) {
            throw new ApiException(HttpStatus.CONFLICT, "room_not_open", "This room isn't taking new players");
        }
        if (!friends.areFriends(from, to)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "not_friends", "You can only invite friends");
        }
        if (members.existsById(new RoomMember.Key(room.getId(), to))) {
            return; // already here
        }
        checkRateLimit(from);
        User sender = users.findById(from).orElseThrow();
        String key = PREFIX + to;
        redis.opsForHash().put(key, normalized,
                from + "|" + room.getKind() + "|" + clock.millis() + "|" + sender.getUsername());
        redis.expire(key, LIFETIME);
    }

    /** Fresh invites to rooms that can still be joined, newest first. Stale ones are dropped. */
    public List<Invite> pending(UUID userId) {
        String key = PREFIX + userId;
        Map<Object, Object> raw = redis.opsForHash().entries(key);
        if (raw.isEmpty()) return List.of();
        List<Invite> out = new ArrayList<>();
        List<Object> drop = new ArrayList<>();
        Instant oldest = clock.instant().minus(LIFETIME);
        raw.forEach((field, value) -> {
            Invite inv = parse(field.toString(), value.toString());
            boolean live = inv != null && inv.sentAt().isAfter(oldest) && rooms.findByCode(inv.roomCode())
                    .filter(InviteService::joinable)
                    .filter(r -> !members.existsById(new RoomMember.Key(r.getId(), userId)))
                    .isPresent();
            if (live) out.add(inv); else drop.add(field);
        });
        if (!drop.isEmpty()) redis.opsForHash().delete(key, drop.toArray());
        out.sort(Comparator.comparing(Invite::sentAt).reversed());
        return out;
    }

    public void dismiss(UUID userId, String code) {
        redis.opsForHash().delete(PREFIX + userId, RoomCodes.normalize(code));
    }

    static boolean joinable(Room room) {
        return room.getKind() == Room.Kind.STUDY
                || (room.getStatus() == Room.Status.WAITING && !room.isRanked());
    }

    static Invite parse(String code, String value) {
        String[] p = value.split("\\|", 4);
        if (p.length != 4) return null;
        try {
            return new Invite(code, Room.Kind.valueOf(p[1]), UUID.fromString(p[0]), p[3],
                    Instant.ofEpochMilli(Long.parseLong(p[2])));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private void checkRateLimit(UUID userId) {
        String key = "invite:rl:" + userId + ":" + clock.millis() / 60_000;
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1) redis.expire(key, Duration.ofSeconds(90));
        if (count != null && count > INVITES_PER_MINUTE) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "too_many_invites", "Slow down a little with the invites.");
        }
    }
}
