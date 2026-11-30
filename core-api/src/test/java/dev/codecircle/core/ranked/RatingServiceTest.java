package dev.codecircle.core.ranked;

import dev.codecircle.core.battle.BattleEvents.MatchFinished;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomEvents;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.room.RoomService;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RatingServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-28T12:00:00Z");

    private final RoomRepository rooms = mock(RoomRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final RatingChangeRepository changes = mock(RatingChangeRepository.class);
    private final Leaderboard leaderboard = mock(Leaderboard.class);
    private final RoomEvents roomEvents = mock(RoomEvents.class);
    private final RatingService service = new RatingService(rooms, users, changes, leaderboard,
            mock(RoomService.class), roomEvents, new TransactionTemplate(mock(PlatformTransactionManager.class)),
            Clock.fixed(NOW, ZoneOffset.UTC));

    private User strong, weak;
    private Room room;

    @BeforeEach
    void setUp() {
        strong = new User("strong", "s@x.test", "h");
        strong.recordRankedGame(1600);
        weak = new User("weak", "w@x.test", "h");
        for (int i = 0; i < 20; i++) strong.recordRankedGame(1600);
        for (int i = 0; i < 20; i++) weak.recordRankedGame(1200);
        room = Room.ranked("RNK234", strong.getId(), 1300, 1500, 30, NOW);
        when(rooms.findById(room.getId())).thenReturn(Optional.of(room));
        List<User> both = List.of(strong, weak).stream().sorted(Comparator.comparing(User::getId)).toList();
        when(users.lockAll(any())).thenReturn(both);
    }

    private MatchFinished finished(User winner) {
        return new MatchFinished(room.getId(), room.getCode(), winner == null ? null : winner.getId(),
                List.of(strong.getId(), weak.getId()), NOW);
    }

    @Test
    void upsetWinMovesRatingsAndUpdatesLeaderboard() {
        List<RatingService.Change> result = service.apply(finished(weak));

        assertThat(weak.getRating()).isEqualTo(1222);
        assertThat(strong.getRating()).isEqualTo(1578);
        assertThat(result).hasSize(2);
        verify(changes, times(2)).save(any(RatingChange.class));
        verify(leaderboard).update(weak.getId(), 1222);
        verify(leaderboard).update(strong.getId(), 1578);
        verify(roomEvents).publish(eq("RNK234"), any());
    }

    @Test
    void noWinnerIsADrawThatFavorsTheWeakerPlayer() {
        service.apply(finished(null));

        assertThat(weak.getRating()).isGreaterThan(1200);
        assertThat(strong.getRating()).isLessThan(1600);
    }

    @Test
    void redeliveredEventChangesNothing() {
        when(changes.existsByKeyRoomId(room.getId())).thenReturn(true);

        assertThat(service.apply(finished(weak))).isEmpty();
        assertThat(weak.getRating()).isEqualTo(1200);
        verify(changes, never()).save(any());
    }

    @Test
    void friendBattlesDontTouchRatings() {
        Room friendly = new Room("FRN234", strong.getId(), 1300, 1500, 30, NOW);
        when(rooms.findById(friendly.getId())).thenReturn(Optional.of(friendly));

        service.apply(new MatchFinished(friendly.getId(), "FRN234", weak.getId(),
                List.of(strong.getId(), weak.getId()), NOW));

        assertThat(weak.getRating()).isEqualTo(1200);
        verify(users, never()).lockAll(any());
    }
}
