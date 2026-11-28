package dev.codecircle.core.battle;

import dev.codecircle.core.battle.BattleEvents.MatchFinished;
import dev.codecircle.core.battle.BattleEvents.VerdictDetected;
import dev.codecircle.core.codeforces.link.CfAccount;
import dev.codecircle.core.codeforces.link.CfAccountRepository;
import dev.codecircle.core.events.KafkaEvents;
import dev.codecircle.core.events.Topics;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomCodes;
import dev.codecircle.core.room.RoomEvents;
import dev.codecircle.core.room.RoomEvents.RoomEvent;
import dev.codecircle.core.room.RoomMember;
import dev.codecircle.core.room.RoomMemberRepository;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.room.RoomService;
import dev.codecircle.core.common.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Records verdicts, decides the winner and ends battles. */
public class BattleService {

    private static final Logger log = LoggerFactory.getLogger(BattleService.class);

    /**
     * How long after the clock runs out a battle stays open. A submission made in the last
     * second can take a while to be judged and polled; it still counts if it lands in time.
     */
    static final Duration GRACE = Duration.ofSeconds(45);

    public record SubmissionView(long id, UUID userId, String handle, String verdict, int passedTests,
                                 Instant submittedAt) {}

    private record Recorded(Room room, SubmissionView submission, boolean won) {}

    private final RoomRepository rooms;
    private final RoomMemberRepository members;
    private final RoomSubmissionRepository submissions;
    private final CfAccountRepository cfAccounts;
    private final RoomService roomService;
    private final RoomEvents roomEvents;
    private final CfWatchStore watches;
    private final KafkaEvents kafka;
    private final TransactionTemplate tx;
    private final Clock clock;

    public BattleService(RoomRepository rooms, RoomMemberRepository members, RoomSubmissionRepository submissions,
                         CfAccountRepository cfAccounts, RoomService roomService, RoomEvents roomEvents,
                         CfWatchStore watches, KafkaEvents kafka, TransactionTemplate tx, Clock clock) {
        this.rooms = rooms;
        this.members = members;
        this.submissions = submissions;
        this.cfAccounts = cfAccounts;
        this.roomService = roomService;
        this.roomEvents = roomEvents;
        this.watches = watches;
        this.kafka = kafka;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * Idempotent: Kafka may deliver the same verdict twice, and the submission id is the
     * primary key. The row lock makes sure only one Accepted can win.
     */
    public void onVerdict(VerdictDetected v) {
        Recorded r = tx.execute(status -> {
            Room room = rooms.lockById(v.roomId()).orElse(null);
            if (room == null || room.getStatus() != Room.Status.RUNNING
                    || v.submittedAt().isAfter(room.getEndsAt())) {
                return null;
            }
            if (submissions.existsById(v.submissionId())) {
                return null;
            }
            CfAccount account = cfAccounts.findByHandle(v.handle()).orElse(null);
            if (account == null || !members.existsById(new RoomMember.Key(room.getId(), account.getUserId()))) {
                return null; // handle was unlinked, or the player left mid-battle
            }
            submissions.save(new RoomSubmission(v.submissionId(), room.getId(), account.getUserId(),
                    v.verdict(), v.passedTests(), v.submittedAt()));
            boolean won = "OK".equals(v.verdict());
            if (won) {
                room.finish(account.getUserId(), clock.instant());
            }
            return new Recorded(room, new SubmissionView(v.submissionId(), account.getUserId(),
                    account.getHandle(), v.verdict(), v.passedTests(), v.submittedAt()), won);
        });
        if (r == null) {
            return;
        }
        publish(r.room(), "verdict", r.submission());
        if (r.won()) {
            afterFinish(r.room());
        }
    }

    /** Ends battles whose clock (plus grace) ran out with nobody Accepted. Safe to run on every instance. */
    public int finishExpired() {
        Instant cutoff = clock.instant().minus(GRACE);
        int finished = 0;
        for (Room candidate : rooms.findByStatusAndEndsAtBefore(Room.Status.RUNNING, cutoff)) {
            Room room = tx.execute(status -> {
                Room locked = rooms.lockById(candidate.getId()).orElse(null);
                if (locked == null || locked.getStatus() != Room.Status.RUNNING) {
                    return null; // someone won, or another instance got here first
                }
                locked.finish(null, clock.instant());
                return locked;
            });
            if (room != null) {
                afterFinish(room);
                finished++;
            }
        }
        return finished;
    }

    public List<SubmissionView> submissions(String code) {
        Room room = rooms.findByCode(RoomCodes.normalize(code))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "room_not_found", "No room with that code"));
        List<RoomSubmission> list = submissions.findByRoomIdOrderBySubmittedAt(room.getId());
        Map<UUID, String> handles = cfAccounts.findAllById(list.stream().map(RoomSubmission::getUserId).toList())
                .stream().collect(Collectors.toMap(CfAccount::getUserId, CfAccount::getHandle));
        return list.stream().map(s -> new SubmissionView(s.getId(), s.getUserId(), handles.get(s.getUserId()),
                s.getVerdict(), s.getPassedTests(), s.getSubmittedAt())).toList();
    }

    private void afterFinish(Room room) {
        List<UUID> players = members.findByKeyRoomIdOrderByJoinedAt(room.getId()).stream()
                .map(RoomMember::getUserId).toList();
        try {
            watches.remove(room.getProblemKey(), cfAccounts.findAllById(players).stream()
                    .map(CfAccount::getHandle).toList());
        } catch (RuntimeException e) {
            log.warn("Couldn't remove watches for room {}; they expire on their own", room.getCode(), e);
        }
        kafka.send(Topics.MATCH_FINISHED, room.getId(), new MatchFinished(room.getId(), room.getCode(),
                room.getWinnerId(), players, room.getFinishedAt()));
        publish(room, "finished", null);
    }

    private void publish(Room room, String type, Object detail) {
        try {
            roomEvents.publish(room.getCode(), new RoomEvent(type, roomService.toView(room), detail));
        } catch (RuntimeException e) {
            log.warn("Couldn't publish {} for room {}", type, room.getCode(), e);
        }
    }
}
