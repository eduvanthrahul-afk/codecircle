package dev.codecircle.core.battle;

import dev.codecircle.core.battle.BattleEvents.MatchFinished;
import dev.codecircle.core.battle.BattleEvents.VerdictDetected;
import dev.codecircle.core.codeforces.link.CfAccount;
import dev.codecircle.core.codeforces.link.CfAccountRepository;
import dev.codecircle.core.events.KafkaEvents;
import dev.codecircle.core.events.Topics;
import dev.codecircle.core.room.ProblemPicker;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomEvents;
import dev.codecircle.core.room.RoomEvents.RoomEvent;
import dev.codecircle.core.room.RoomMember;
import dev.codecircle.core.room.RoomMemberRepository;
import dev.codecircle.core.room.RoomProblems;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.room.RoomService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BattleServiceTest {

    private static final Instant START = Instant.parse("2026-11-28T10:00:00Z");

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    private final RoomRepository rooms = mock(RoomRepository.class);
    private final RoomMemberRepository members = mock(RoomMemberRepository.class);
    private final RoomSubmissionRepository submissions = mock(RoomSubmissionRepository.class);
    private final CfAccountRepository cfAccounts = mock(CfAccountRepository.class);
    private final RoomEvents roomEvents = mock(RoomEvents.class);
    private final CfWatchStore watches = mock(CfWatchStore.class);
    private final KafkaEvents kafka = mock(KafkaEvents.class);
    private final RoomProblems problems = mock(RoomProblems.class);
    private final List<RoomSubmission> saved = new ArrayList<>();
    private Room room;

    private static final ProblemPicker.Picked P1 = new ProblemPicker.Picked(1520, "B", "Some Problem", 1400);
    private static final ProblemPicker.Picked P2 = new ProblemPicker.Picked(1700, "C", "Harder Problem", 1600);

    private BattleService serviceAt(Instant now) {
        return new BattleService(rooms, members, submissions, problems, cfAccounts, mock(RoomService.class), roomEvents,
                watches, kafka, new TransactionTemplate(mock(PlatformTransactionManager.class)),
                Clock.fixed(now, ZoneOffset.UTC));
    }

    @BeforeEach
    void setUp() {
        room = new Room("ABC234", alice, 1200, 1600, 30, START);
        room.start(P1, START);
        when(problems.of(room.getId())).thenReturn(List.of(P1));
        when(rooms.lockById(room.getId())).thenReturn(Optional.of(room));
        // The repository remembers what was saved, like the real one inside the transaction.
        when(submissions.save(any(RoomSubmission.class))).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        when(submissions.findByRoomIdOrderBySubmittedAt(room.getId())).thenAnswer(inv -> List.copyOf(saved));
        CfAccount a = new CfAccount(alice, "Alice_cf", 1500, START);
        CfAccount b = new CfAccount(bob, "bob_cf", 1400, START);
        when(cfAccounts.findByHandle("alice_cf")).thenReturn(Optional.of(a));
        when(cfAccounts.findByHandle("bob_cf")).thenReturn(Optional.of(b));
        when(cfAccounts.findAllById(any())).thenReturn(List.of(a, b));
        when(members.existsById(any(RoomMember.Key.class))).thenReturn(true);
        when(members.findByKeyRoomIdOrderByJoinedAt(room.getId())).thenReturn(List.of(
                new RoomMember(room.getId(), alice, START), new RoomMember(room.getId(), bob, START)));
    }

    private VerdictDetected verdict(long id, String handle, String verdict, int minutesIn) {
        return verdict(id, handle, verdict, minutesIn, "1520B");
    }

    private VerdictDetected verdict(long id, String handle, String verdict, int minutesIn, String problemKey) {
        return new VerdictDetected(id, room.getId(), handle, verdict, 3, START.plusSeconds(minutesIn * 60L), problemKey);
    }

    private void twoProblems() {
        when(problems.of(room.getId())).thenReturn(List.of(P1, P2));
    }

    @Test
    void wrongAnswerIsRecordedAndBroadcastButDoesNotEndTheBattle() {
        serviceAt(START.plusSeconds(300)).onVerdict(verdict(1, "bob_cf", "WRONG_ANSWER", 5));

        verify(submissions).save(any(RoomSubmission.class));
        ArgumentCaptor<RoomEvent> event = ArgumentCaptor.forClass(RoomEvent.class);
        verify(roomEvents).publish(eq("ABC234"), event.capture());
        assertThat(event.getValue().type()).isEqualTo("verdict");
        assertThat(room.getStatus()).isEqualTo(Room.Status.RUNNING);
        verify(kafka, never()).send(any(), any(), any());
    }

    @Test
    void firstAcceptedWinsAndEndsTheBattle() {
        serviceAt(START.plusSeconds(600)).onVerdict(verdict(2, "alice_cf", "OK", 10));

        assertThat(room.getStatus()).isEqualTo(Room.Status.FINISHED);
        assertThat(room.getWinnerId()).isEqualTo(alice);
        verify(watches).remove("1520B", List.of("Alice_cf", "bob_cf"));
        ArgumentCaptor<Object> finished = ArgumentCaptor.forClass(Object.class);
        verify(kafka).send(eq(Topics.MATCH_FINISHED), eq(room.getId()), finished.capture());
        assertThat(((MatchFinished) finished.getValue()).winnerId()).isEqualTo(alice);
    }

    @Test
    void acceptedAfterSomeoneAlreadyWonIsIgnored() {
        BattleService service = serviceAt(START.plusSeconds(700));
        service.onVerdict(verdict(2, "alice_cf", "OK", 10));
        service.onVerdict(verdict(3, "bob_cf", "OK", 11));

        assertThat(room.getWinnerId()).isEqualTo(alice);
    }

    @Test
    void redeliveredVerdictIsIgnored() {
        when(submissions.existsById(4L)).thenReturn(true);

        serviceAt(START.plusSeconds(600)).onVerdict(verdict(4, "alice_cf", "OK", 10));

        assertThat(room.getStatus()).isEqualTo(Room.Status.RUNNING);
        verify(submissions, never()).save(any());
    }

    @Test
    void submissionAfterTheClockDoesNotCount() {
        serviceAt(START.plusSeconds(31 * 60)).onVerdict(verdict(5, "alice_cf", "OK", 31));

        assertThat(room.getStatus()).isEqualTo(Room.Status.RUNNING);
    }

    @Test
    void playerWhoLeftCannotWin() {
        when(members.existsById(new RoomMember.Key(room.getId(), bob))).thenReturn(false);

        serviceAt(START.plusSeconds(600)).onVerdict(verdict(6, "bob_cf", "OK", 10));

        assertThat(room.getStatus()).isEqualTo(Room.Status.RUNNING);
    }

    @Test
    void expiredBattlesEndWithNoWinner() {
        Instant now = START.plusSeconds(30 * 60).plus(BattleService.GRACE).plusSeconds(1);
        when(rooms.findByStatusAndEndsAtBefore(eq(Room.Status.RUNNING), any())).thenReturn(List.of(room));

        assertThat(serviceAt(now).finishExpired()).isEqualTo(1);
        assertThat(room.getStatus()).isEqualTo(Room.Status.FINISHED);
        assertThat(room.getWinnerId()).isNull();
        assertThat(room.getFinishedAt()).isEqualTo(now);
    }

    @Test
    void verdictFromBeforeRoundsCountsForTheOnlyProblem() {
        serviceAt(START.plusSeconds(600)).onVerdict(verdict(7, "alice_cf", "OK", 10, null));

        assertThat(room.getWinnerId()).isEqualTo(alice);
    }

    @Test
    void verdictOnAProblemOutsideTheRoundIsIgnored() {
        serviceAt(START.plusSeconds(600)).onVerdict(verdict(8, "alice_cf", "OK", 10, "4A"));

        assertThat(room.getStatus()).isEqualTo(Room.Status.RUNNING);
        verify(submissions, never()).save(any());
    }

    @Test
    void inARoundYouWinBySolvingEveryProblem() {
        twoProblems();
        BattleService service = serviceAt(START.plusSeconds(1200));

        service.onVerdict(verdict(10, "alice_cf", "OK", 5, "1520B"));
        assertThat(room.getStatus()).isEqualTo(Room.Status.RUNNING);
        assertThat(saved.getLast().getProblemPosition()).isZero();

        service.onVerdict(verdict(11, "alice_cf", "OK", 6, "1520B")); // the same problem again
        assertThat(room.getStatus()).isEqualTo(Room.Status.RUNNING);

        service.onVerdict(verdict(12, "alice_cf", "OK", 15, "1700C"));
        assertThat(room.getWinnerId()).isEqualTo(alice);
        verify(watches).remove("1520B", List.of("Alice_cf", "bob_cf"));
        verify(watches).remove("1700C", List.of("Alice_cf", "bob_cf"));
    }

    @Test
    void whenARoundTimesOutTheMostSolvedWins() {
        twoProblems();
        BattleService during = serviceAt(START.plusSeconds(1200));
        during.onVerdict(verdict(20, "alice_cf", "OK", 4, "1520B"));
        during.onVerdict(verdict(21, "bob_cf", "OK", 6, "1520B"));
        during.onVerdict(verdict(22, "bob_cf", "WRONG_ANSWER", 20, "1700C"));
        when(rooms.findByStatusAndEndsAtBefore(eq(Room.Status.RUNNING), any())).thenReturn(List.of(room));

        serviceAt(START.plusSeconds(31 * 60 + 50)).finishExpired();

        assertThat(room.getWinnerId()).isEqualTo(alice); // same count, alice got there first
    }
}
