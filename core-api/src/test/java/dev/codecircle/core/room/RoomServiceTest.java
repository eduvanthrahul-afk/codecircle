package dev.codecircle.core.room;

import dev.codecircle.core.codeforces.CfSolvedCache;
import dev.codecircle.core.codeforces.CodeforcesException;
import dev.codecircle.core.codeforces.link.CfAccount;
import dev.codecircle.core.codeforces.link.CfAccountRepository;
import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RoomServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");

    private final UUID host = UUID.randomUUID();
    private final UUID guest = UUID.randomUUID();

    private RoomRepository rooms;
    private RoomMemberRepository members;
    private CfAccountRepository cfAccounts;
    private CfSolvedCache solved;
    private ProblemPicker picker;
    private final RoomListener listener = mock(RoomListener.class);
    private RoomService service;
    private Room room;
    private final List<RoomMember> memberRows = new ArrayList<>();

    @BeforeEach
    void setUp() {
        rooms = mock(RoomRepository.class);
        members = mock(RoomMemberRepository.class);
        cfAccounts = mock(CfAccountRepository.class);
        solved = mock(CfSolvedCache.class);
        picker = mock(ProblemPicker.class);
        UserRepository users = mock(UserRepository.class);
        TransactionTemplate tx = new TransactionTemplate(mock(PlatformTransactionManager.class));
        service = new RoomService(rooms, members, users, cfAccounts, solved, picker,
                new RoomCodes(), tx, Clock.fixed(NOW, ZoneOffset.UTC), listener);

        room = new Room("ABC234", host, 1200, 1600, 30, NOW);
        when(rooms.findByCode("ABC234")).thenReturn(Optional.of(room));
        when(rooms.lockByCode("ABC234")).thenReturn(Optional.of(room));
        when(members.findByKeyRoomIdOrderByJoinedAt(room.getId())).thenAnswer(inv -> List.copyOf(memberRows));
        when(members.countByKeyRoomId(room.getId())).thenAnswer(inv -> (long) memberRows.size());
        memberRows.add(new RoomMember(room.getId(), host, NOW));
    }

    private void addGuest() {
        memberRows.add(new RoomMember(room.getId(), guest, NOW.plusSeconds(1)));
    }

    private void bothLinked() {
        when(cfAccounts.findAllById(any())).thenReturn(List.of(
                new CfAccount(host, "host_cf", 1500, NOW), new CfAccount(guest, "guest_cf", 1400, NOW)));
    }

    @Test
    void rejectsInvalidRatingRange() {
        assertThatThrownBy(() -> service.create(host, 1800, 1200, 30)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.create(host, 500, 1200, 30)).isInstanceOf(ApiException.class);
    }

    @Test
    void joinIsRejectedWhenRoomIsFull() {
        for (int i = memberRows.size(); i < RoomService.MAX_MEMBERS; i++) {
            memberRows.add(new RoomMember(room.getId(), UUID.randomUUID(), NOW));
        }

        assertThatThrownBy(() -> service.join(guest, "abc234"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("room_full"));
    }

    @Test
    void startPicksProblemUnsolvedByEveryone() {
        addGuest();
        bothLinked();
        when(solved.solved("host_cf")).thenReturn(Set.of("1A", "2B"));
        when(solved.solved("guest_cf")).thenReturn(Set.of("3C"));
        when(picker.pick(eq(1200), eq(1600), eq(Set.of("1A", "2B", "3C"))))
                .thenReturn(Optional.of(new ProblemPicker.Picked(1520, "B", "Some Problem", 1400)));

        RoomService.RoomView view = service.start(host, "ABC234");

        assertThat(view.status()).isEqualTo(Room.Status.RUNNING);
        assertThat(view.problem().url()).isEqualTo("https://codeforces.com/problemset/problem/1520/B");
        assertThat(view.endsAt()).isEqualTo(NOW.plusSeconds(30 * 60));
        verify(listener).battleStarted(eq(room), anyList());
        verify(listener).roomChanged("ABC234", "started", view);
    }

    @Test
    void joiningPublishesAnUpdateButRejoiningDoesNot() {
        when(members.existsById(new RoomMember.Key(room.getId(), guest))).thenReturn(false);
        service.join(guest, "abc234");
        verify(listener).roomChanged(eq("ABC234"), eq("joined"), any());

        when(members.existsById(new RoomMember.Key(room.getId(), host))).thenReturn(true);
        service.join(host, "ABC234");
        verify(listener, times(1)).roomChanged(eq("ABC234"), eq("joined"), any());
    }

    @Test
    void lastPlayerLeavingAWaitingRoomClosesIt() {
        when(members.existsById(new RoomMember.Key(room.getId(), host))).thenReturn(true);
        when(members.findByKeyRoomIdOrderByJoinedAt(room.getId())).thenReturn(List.of());

        service.leave(host, "ABC234");

        verify(rooms).delete(room);
        verify(listener).roomChanged("ABC234", "closed", null);
    }

    @Test
    void onlyHostCanStart() {
        addGuest();

        assertThatThrownBy(() -> service.start(guest, "ABC234"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("not_host"));
    }

    @Test
    void needsTwoPlayers() {
        assertThatThrownBy(() -> service.start(host, "ABC234"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("not_enough_players"));
    }

    @Test
    void everyoneMustHaveLinkedHandle() {
        addGuest();
        when(cfAccounts.findAllById(any())).thenReturn(List.of(new CfAccount(host, "host_cf", 1500, NOW)));

        assertThatThrownBy(() -> service.start(host, "ABC234"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("handles_missing"));
    }

    @Test
    void codeforcesOutageDoesNotStartRoom() {
        addGuest();
        bothLinked();
        when(solved.solved("host_cf")).thenThrow(new CodeforcesException("down"));

        assertThatThrownBy(() -> service.start(host, "ABC234"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("codeforces_unavailable"));
        assertThat(room.getStatus()).isEqualTo(Room.Status.WAITING);
        verify(picker, never()).pick(anyInt(), anyInt(), anySet());
    }

    @Test
    void studyRoomsCannotStartABattle() {
        Room study = Room.study("STD234", host, NOW);
        when(rooms.findByCode("STD234")).thenReturn(Optional.of(study));

        assertThatThrownBy(() -> service.start(host, "STD234"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("study_room"));
    }

    @Test
    void onlyTheHostLocksTheWhiteboard() {
        Room study = Room.study("STD234", host, NOW);
        when(rooms.lockByCode("STD234")).thenReturn(Optional.of(study));

        assertThatThrownBy(() -> service.setWhiteboardLock(guest, "STD234", true))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("not_host"));

        RoomService.RoomView view = service.setWhiteboardLock(host, "std234", true);
        assertThat(view.whiteboardLocked()).isTrue();
        assertThat(view.kind()).isEqualTo(Room.Kind.STUDY);
        verify(listener).roomChanged("STD234", "board_locked", view);
    }

    @Test
    void battleRoomsHaveNoWhiteboard() {
        assertThatThrownBy(() -> service.setWhiteboardLock(host, "ABC234", true))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("not_a_study_room"));
    }

    @Test
    void rankedRoomsAreClosedToOthersAndCantBeLeftMidMatch() {
        Room ranked = Room.ranked("RNK234", host, 1300, 1500, 30, NOW);
        when(rooms.lockByCode("RNK234")).thenReturn(Optional.of(ranked));
        when(members.existsById(new RoomMember.Key(ranked.getId(), guest))).thenReturn(false);
        assertThatThrownBy(() -> service.join(guest, "RNK234"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("ranked_room"));

        ranked.start(new ProblemPicker.Picked(1520, "B", "x", 1400), NOW);
        when(members.existsById(new RoomMember.Key(ranked.getId(), host))).thenReturn(true);
        assertThatThrownBy(() -> service.leave(host, "RNK234"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("ranked_in_progress"));
    }

    @Test
    void rankedMatchThatCantStartIsRemoved() {
        when(rooms.existsByCode(any())).thenReturn(false);
        when(rooms.findByCode(any())).thenAnswer(inv -> Optional.of(Room.ranked(inv.getArgument(0), host, 1300, 1500, 30, NOW)));
        when(members.findByKeyRoomIdOrderByJoinedAt(any())).thenReturn(List.of(
                new RoomMember(room.getId(), host, NOW), new RoomMember(room.getId(), guest, NOW)));
        when(cfAccounts.findAllById(any())).thenReturn(List.of(new CfAccount(host, "host_cf", 1500, NOW)));
        when(rooms.findById(any())).thenReturn(Optional.of(room));

        assertThatThrownBy(() -> service.createRankedBattle(host, guest, 1300, 1500))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("handles_missing"));
        verify(rooms).delete(room);
    }

    @Test
    void hostLeavingHandsRoomToNextMember() {
        addGuest();
        when(members.existsById(new RoomMember.Key(room.getId(), host))).thenReturn(true);
        when(members.findByKeyRoomIdOrderByJoinedAt(room.getId()))
                .thenReturn(List.of(new RoomMember(room.getId(), guest, NOW.plusSeconds(1))));

        service.leave(host, "ABC234");

        assertThat(room.getHostId()).isEqualTo(guest);
    }
}
