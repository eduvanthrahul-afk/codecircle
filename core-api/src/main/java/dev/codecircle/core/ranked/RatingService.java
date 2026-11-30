package dev.codecircle.core.ranked;

import dev.codecircle.core.battle.BattleEvents.MatchFinished;
import dev.codecircle.core.ranked.RatingChange.Result;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomEvents;
import dev.codecircle.core.room.RoomEvents.RoomEvent;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.room.RoomService;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Applies Elo after a ranked match. Runs as the {@code ratings} consumer of match.finished,
 * so a slow rating update never delays the battle itself.
 */
public class RatingService {

    private static final Logger log = LoggerFactory.getLogger(RatingService.class);

    public record Change(UUID userId, Result result, int before, int after) {}

    private final RoomRepository rooms;
    private final UserRepository users;
    private final RatingChangeRepository changes;
    private final Leaderboard leaderboard;
    private final RoomService roomService;
    private final RoomEvents roomEvents;
    private final TransactionTemplate tx;
    private final Clock clock;

    public RatingService(RoomRepository rooms, UserRepository users, RatingChangeRepository changes,
                         Leaderboard leaderboard, RoomService roomService, RoomEvents roomEvents,
                         TransactionTemplate tx, Clock clock) {
        this.rooms = rooms;
        this.users = users;
        this.changes = changes;
        this.leaderboard = leaderboard;
        this.roomService = roomService;
        this.roomEvents = roomEvents;
        this.tx = tx;
        this.clock = clock;
    }

    /** Idempotent: a redelivered event finds the rows it already wrote and does nothing. */
    public List<Change> apply(MatchFinished match) {
        record Applied(Room room, List<Change> changes) {}
        Applied applied = tx.execute(status -> {
            Room room = rooms.findById(match.roomId()).orElse(null);
            if (room == null || !room.isRanked() || changes.existsByKeyRoomId(room.getId())) {
                return null;
            }
            if (match.players().size() != 2) {
                log.warn("Ranked room {} finished with {} players; skipping ratings", room.getCode(), match.players().size());
                return null;
            }
            List<User> locked = users.lockAll(match.players()); // id order, so concurrent matches can't deadlock
            User a = locked.get(0), b = locked.get(1);
            double scoreA = match.winnerId() == null ? 0.5 : match.winnerId().equals(a.getId()) ? 1 : 0;

            int newA = Elo.next(a.getRating(), b.getRating(), scoreA, a.getRankedGames());
            int newB = Elo.next(b.getRating(), a.getRating(), 1 - scoreA, b.getRankedGames());
            Instant now = clock.instant();
            Change ca = new Change(a.getId(), result(scoreA), a.getRating(), newA);
            Change cb = new Change(b.getId(), result(1 - scoreA), b.getRating(), newB);
            changes.save(new RatingChange(room.getId(), a.getId(), b.getId(), ca.result(), ca.before(), ca.after(), now));
            changes.save(new RatingChange(room.getId(), b.getId(), a.getId(), cb.result(), cb.before(), cb.after(), now));
            a.recordRankedGame(newA);
            b.recordRankedGame(newB);
            return new Applied(room, List.of(ca, cb));
        });
        if (applied == null) {
            return List.of();
        }
        applied.changes().forEach(c -> leaderboard.update(c.userId(), c.after()));
        try {
            roomEvents.publish(applied.room().getCode(), new RoomEvent("rated",
                    roomService.toView(applied.room()), Map.of("changes", applied.changes())));
        } catch (RuntimeException e) {
            log.warn("Couldn't publish ratings for room {}", applied.room().getCode(), e);
        }
        return applied.changes();
    }

    private static Result result(double score) {
        return score == 1 ? Result.WIN : score == 0 ? Result.LOSS : Result.DRAW;
    }
}
