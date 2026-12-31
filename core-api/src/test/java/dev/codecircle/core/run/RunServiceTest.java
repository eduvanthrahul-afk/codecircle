package dev.codecircle.core.run;

import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.events.KafkaEvents;
import dev.codecircle.core.events.Topics;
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
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RunServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-28T12:00:00Z");

    private final RoomRepository rooms = mock(RoomRepository.class);
    private final RoomMemberRepository members = mock(RoomMemberRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final KafkaEvents kafka = mock(KafkaEvents.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final RunQueue queue = mock(RunQueue.class);
    private final AtomicLong counter = new AtomicLong();
    private final User user = new User("rahul", "r@x.test", "h");
    private RunService service;
    private Room study;

    @BeforeEach
    void setUp() {
        service = new RunService(rooms, members, users, mock(RoomService.class), mock(RoomEvents.class), kafka,
                redis, queue, Clock.fixed(NOW, ZoneOffset.UTC));
        study = Room.study("STD234", user.getId(), NOW);
        when(rooms.findByCode("STD234")).thenReturn(Optional.of(study));
        when(members.existsById(new RoomMember.Key(study.getId(), user.getId()))).thenReturn(true);
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        when(kafka.send(any(), any(), any())).thenReturn(CompletableFuture.completedFuture(null));
        when(redis.opsForValue()).thenReturn(values);
        when(values.increment(anyString())).thenAnswer(inv -> counter.incrementAndGet());
    }

    @Test
    void queuesTheRunKeyedByRoom() {
        RunService.RunAccepted accepted = service.request(user.getId(), "std234", "cpp", "int main(){}", "1 2");

        ArgumentCaptor<Object> job = ArgumentCaptor.forClass(Object.class);
        verify(kafka).send(eq(Topics.CODE_RUN_REQUESTED), eq("STD234"), job.capture());
        RunService.RunRequested sent = (RunService.RunRequested) job.getValue();
        assertThat(sent.runId()).isEqualTo(accepted.runId());
        assertThat(sent.username()).isEqualTo("rahul");
        assertThat(sent.stdin()).isEqualTo("1 2");
    }

    @Test
    void reportsHowManyRunsAreAhead() {
        when(queue.add(any())).thenReturn(4L);
        assertThat(service.request(user.getId(), "STD234", "cpp", "int main(){}", "").ahead()).isEqualTo(4);
        verify(queue, never()).remove(any());
    }

    @Test
    void aRunThatCouldNotBeQueuedStopsCounting() {
        when(kafka.send(any(), any(), any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("down")));
        UUID runId = service.request(user.getId(), "STD234", "cpp", "int main(){}", "").runId();
        verify(queue).remove(runId);
    }

    @Test
    void rejectsBadInput() {
        assertCode(() -> service.request(user.getId(), "STD234", "rust", "x", ""), "invalid_language");
        assertCode(() -> service.request(user.getId(), "STD234", "cpp", "  ", ""), "empty_source");
        assertCode(() -> service.request(user.getId(), "STD234", "cpp", "x".repeat(RunService.MAX_SOURCE_BYTES + 1), ""),
                "source_too_large");
        verify(kafka, never()).send(any(), any(), any());
    }

    @Test
    void onlyMembersOfStudyRoomsCanRun() {
        UUID stranger = UUID.randomUUID();
        assertCode(() -> service.request(stranger, "STD234", "cpp", "x", ""), "not_a_member");

        Room battle = new Room("BAT234", user.getId(), 800, 1200, 30, NOW);
        when(rooms.findByCode("BAT234")).thenReturn(Optional.of(battle));
        assertCode(() -> service.request(user.getId(), "BAT234", "cpp", "x", ""), "not_a_study_room");
    }

    @Test
    void rateLimitedPerUserPerMinute() {
        for (int i = 0; i < RunService.RUNS_PER_MINUTE; i++) {
            service.request(user.getId(), "STD234", "python", "print(1)", "");
        }
        assertCode(() -> service.request(user.getId(), "STD234", "python", "print(1)", ""), "too_many_runs");
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }
}
