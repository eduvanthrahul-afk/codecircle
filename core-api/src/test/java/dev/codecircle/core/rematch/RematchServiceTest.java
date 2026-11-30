package dev.codecircle.core.rematch;

import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.ranked.MatchmakingService;
import dev.codecircle.core.room.ProblemPicker;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomEvents;
import dev.codecircle.core.room.RoomMember;
import dev.codecircle.core.room.RoomMemberRepository;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.room.RoomService;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class RematchServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");

    private final UUID alice = UUID.randomUUID(), bob = UUID.randomUUID();
    private final Map<String, String> values = new HashMap<>();
    private final Map<String, Set<String>> sets = new HashMap<>();

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final RoomRepository rooms = mock(RoomRepository.class);
    private final RoomMemberRepository members = mock(RoomMemberRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final RoomService roomService = mock(RoomService.class);
    private final MatchmakingService matchmaking = mock(MatchmakingService.class);
    private final RoomEvents events = mock(RoomEvents.class);
    private RematchService service;

    @BeforeEach
    void setUp() {
        // A tiny in-memory Redis: just the calls RematchService makes.
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        SetOperations<String, String> setOps = mock(SetOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(redis.opsForSet()).thenReturn(setOps);
        when(ops.get(anyString())).thenAnswer(inv -> values.get((String) inv.getArgument(0)));
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(inv -> values.putIfAbsent(inv.getArgument(0), inv.getArgument(1)) == null);
        org.mockito.Mockito.doAnswer(inv -> values.put(inv.getArgument(0), inv.getArgument(1)))
                .when(ops).set(anyString(), anyString(), any(Duration.class));
        when(ops.increment(anyString())).thenAnswer(inv -> {
            String k = inv.getArgument(0);
            long n = Long.parseLong(values.getOrDefault(k, "0")) + 1;
            values.put(k, String.valueOf(n));
            return n;
        });
        when(redis.delete(anyString())).thenAnswer(inv -> values.remove((String) inv.getArgument(0)) != null
                | sets.remove((String) inv.getArgument(0)) != null);
        when(setOps.add(anyString(), any(String[].class))).thenAnswer(inv -> {
            Set<String> s = sets.computeIfAbsent(inv.getArgument(0), k -> new LinkedHashSet<>());
            s.add(inv.getArgument(1));
            return 1L;
        });
        when(setOps.members(anyString())).thenAnswer(inv -> sets.getOrDefault((String) inv.getArgument(0), Set.of()));

        User a = user(alice), b = user(bob);
        when(users.findById(any())).thenAnswer(inv -> Optional.of(alice.equals(inv.getArgument(0)) ? a : b));
        when(users.findAllById(any())).thenReturn(List.of(a, b));
        when(matchmaking.problemRange(any(), any(), anyInt(), anyInt())).thenReturn(new int[] {1300, 1500});
        service = new RematchService(redis, rooms, members, users, roomService, matchmaking, events);
    }

    private User user(UUID id) {
        User u = mock(User.class);
        when(u.getId()).thenReturn(id);
        when(u.getUsername()).thenReturn(id.equals(alice) ? "alice" : "bob");
        when(u.getRating()).thenReturn(1400);
        return u;
    }

    private Room finished(Room room) {
        room.start(new ProblemPicker.Picked(1520, "B", "x", 1400), NOW);
        room.finish(alice, NOW.plusSeconds(60));
        when(rooms.findByCode(room.getCode())).thenReturn(Optional.of(room));
        when(members.findByKeyRoomIdOrderByJoinedAt(room.getId())).thenReturn(List.of(
                new RoomMember(room.getId(), alice, NOW), new RoomMember(room.getId(), bob, NOW)));
        return room;
    }

    private static RoomService.RoomView view(String code) {
        return new RoomService.RoomView(code, Room.Status.WAITING, null, 1200, 1600, 30, List.of(), null,
                null, null, null, Room.Kind.BATTLE, false, false, List.of(), List.of(), 1, true);
    }

    @Test
    void friendRematchMakesOneRoomThatEveryoneJoins() {
        finished(Room.battle("FRD234", alice, 1200, 1600, 45, List.of("dp"), 2, false, NOW));
        when(roomService.create(eq(bob), any(RoomService.BattleOptions.class))).thenReturn(view("NEW234"));

        assertThat(service.request(bob, "frd234").roomCode()).isEqualTo("NEW234");
        assertThat(service.request(alice, "FRD234").roomCode()).isEqualTo("NEW234");

        verify(roomService, times(1)).create(eq(bob), eq(new RoomService.BattleOptions(1200, 1600, 45, List.of("dp"), 2, false)));
        verify(roomService).join(alice, "NEW234");
        verify(events).publish(eq("FRD234"), any());
    }

    @Test
    void rankedRematchNeedsBothPlayers() {
        finished(Room.ranked("RNK234", alice, 1300, 1500, 30, NOW));
        when(roomService.createRankedBattle(alice, bob, 1300, 1500)).thenReturn(view("RMT234"));

        RematchService.Status first = service.request(alice, "RNK234");
        assertThat(first.roomCode()).isNull();
        assertThat(first.votes()).containsExactly(alice);
        verify(roomService, never()).createRankedBattle(any(), any(), anyInt(), anyInt());

        RematchService.Status second = service.request(bob, "RNK234");
        assertThat(second.roomCode()).isEqualTo("RMT234");
        verify(matchmaking).leave(alice);
        verify(matchmaking).leave(bob);
        assertThat(service.status("RNK234").roomCode()).isEqualTo("RMT234");
    }

    @Test
    void aPairCanOnlyRematchRankedAFewTimesADay() {
        for (int i = 0; i < RematchService.RANKED_REMATCHES_PER_DAY; i++) {
            String code = "RK" + i + "234";
            finished(Room.ranked(code, alice, 1300, 1500, 30, NOW));
            when(roomService.createRankedBattle(alice, bob, 1300, 1500)).thenReturn(view("NX" + i + "234"));
            service.request(alice, code);
            service.request(bob, code);
        }
        finished(Room.ranked("RK9234", alice, 1300, 1500, 30, NOW));
        service.request(alice, "RK9234");

        assertThatThrownBy(() -> service.request(bob, "RK9234"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("rematch_limit"));
        assertThat(service.status("RK9234").votes()).isEmpty(); // the vote starts over
    }

    @Test
    void onlyPlayersOfAFinishedBattleCanAsk() {
        Room running = new Room("RUN234", alice, 1200, 1600, 30, NOW);
        running.start(new ProblemPicker.Picked(1520, "B", "x", 1400), NOW);
        when(rooms.findByCode("RUN234")).thenReturn(Optional.of(running));
        assertThatThrownBy(() -> service.request(alice, "RUN234"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("not_finished"));

        finished(Room.battle("FIN234", alice, 1200, 1600, 30, List.of(), 1, true, NOW));
        assertThatThrownBy(() -> service.request(UUID.randomUUID(), "FIN234"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("not_a_member"));
    }
}
