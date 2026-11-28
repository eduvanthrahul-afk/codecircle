package dev.codecircle.core.codeforces.link;

import dev.codecircle.core.codeforces.CfModels.CfAuthor;
import dev.codecircle.core.codeforces.CfModels.CfMember;
import dev.codecircle.core.codeforces.CfModels.CfProblem;
import dev.codecircle.core.codeforces.CfModels.CfSubmission;
import dev.codecircle.core.codeforces.CfModels.CfUser;
import dev.codecircle.core.codeforces.CodeforcesClient;
import dev.codecircle.core.codeforces.CodeforcesException;
import dev.codecircle.core.common.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CfLinkServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
    private final UUID userId = UUID.randomUUID();

    private CodeforcesClient cf;
    private CfAccountRepository accounts;
    private InMemoryPending pending;
    private CfLinkService service;

    @BeforeEach
    void setUp() {
        cf = mock(CodeforcesClient.class);
        accounts = mock(CfAccountRepository.class);
        pending = new InMemoryPending();
        service = new CfLinkService(cf, accounts, pending, Clock.fixed(NOW, ZoneOffset.UTC));
        when(cf.userInfo("Rahul_E")).thenReturn(Optional.of(new CfUser("Rahul_E", 1503, 1550, "specialist")));
        when(cf.userInfo("rahul_e")).thenReturn(Optional.of(new CfUser("Rahul_E", 1503, 1550, "specialist")));
    }

    @Test
    void startStoresPendingWithCodeforcesSpelling() {
        var challenge = service.start(userId, "  rahul_e ");

        assertThat(challenge.handle()).isEqualTo("Rahul_E");
        assertThat(challenge.problemUrl()).endsWith("/problemset/problem/4/A");
        assertThat(pending.get(userId)).contains(new PendingVerificationStore.Pending("Rahul_E", NOW));
    }

    @Test
    void startRejectsUnknownHandle() {
        when(cf.userInfo("ghost_user")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.start(userId, "ghost_user"))
                .isInstanceOf(ApiException.class).hasMessageContaining("No Codeforces user");
    }

    @Test
    void startRejectsHandleLinkedElsewhere() {
        when(accounts.handleLinked("Rahul_E")).thenReturn(true);

        assertThatThrownBy(() -> service.start(userId, "Rahul_E"))
                .isInstanceOf(ApiException.class).hasMessageContaining("another account");
    }

    @Test
    void confirmLinksWhenFreshCompileErrorOn4AExists() {
        service.start(userId, "Rahul_E");
        when(cf.userStatus("Rahul_E", 10)).thenReturn(List.of(
                submission("Rahul_E", 4, "A", "COMPILATION_ERROR", NOW.plusSeconds(40))));

        CfAccount account = service.confirm(userId);

        assertThat(account.getHandle()).isEqualTo("Rahul_E");
        assertThat(account.getCfRating()).isEqualTo(1503);
        verify(accounts).saveAndFlush(any());
        assertThat(pending.get(userId)).isEmpty();
    }

    @Test
    void oldCompileErrorDoesNotCount() {
        service.start(userId, "Rahul_E");
        when(cf.userStatus("Rahul_E", 10)).thenReturn(List.of(
                submission("Rahul_E", 4, "A", "COMPILATION_ERROR", NOW.minus(Duration.ofDays(3)))));

        assertThatThrownBy(() -> service.confirm(userId)).isInstanceOf(ApiException.class);
        verify(accounts, never()).saveAndFlush(any());
    }

    @Test
    void wrongProblemOrVerdictDoesNotCount() {
        service.start(userId, "Rahul_E");
        when(cf.userStatus("Rahul_E", 10)).thenReturn(List.of(
                submission("Rahul_E", 4, "B", "COMPILATION_ERROR", NOW.plusSeconds(10)),
                submission("Rahul_E", 4, "A", "WRONG_ANSWER", NOW.plusSeconds(20))));

        assertThatThrownBy(() -> service.confirm(userId)).isInstanceOf(ApiException.class);
    }

    @Test
    void confirmWithoutStartFails() {
        assertThatThrownBy(() -> service.confirm(userId))
                .isInstanceOf(ApiException.class).hasMessageContaining("Start linking again");
    }

    @Test
    void codeforcesOutageBecomesServiceUnavailable() {
        when(cf.userInfo("Rahul_E")).thenThrow(new CodeforcesException("down"));

        assertThatThrownBy(() -> service.start(userId, "Rahul_E"))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("codeforces_unavailable"));
    }

    private static CfSubmission submission(String handle, int contest, String index, String verdict, Instant at) {
        return new CfSubmission(at.toEpochMilli(), contest, at.getEpochSecond(),
                new CfProblem(contest, index, "p", 800, List.of()),
                new CfAuthor(List.of(new CfMember(handle))), verdict, 0);
    }

    static class InMemoryPending implements PendingVerificationStore {
        private final Map<UUID, Pending> map = new HashMap<>();
        public void put(UUID id, Pending p, Duration ttl) { map.put(id, p); }
        public Optional<Pending> get(UUID id) { return Optional.ofNullable(map.get(id)); }
        public void remove(UUID id) { map.remove(id); }
    }
}
