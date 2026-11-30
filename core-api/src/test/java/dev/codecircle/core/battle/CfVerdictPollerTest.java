package dev.codecircle.core.battle;

import dev.codecircle.core.battle.BattleEvents.VerdictDetected;
import dev.codecircle.core.battle.CfWatchStore.Watch;
import dev.codecircle.core.codeforces.CfModels.CfAuthor;
import dev.codecircle.core.codeforces.CfModels.CfMember;
import dev.codecircle.core.codeforces.CfModels.CfProblem;
import dev.codecircle.core.codeforces.CfModels.CfSubmission;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CfVerdictPollerTest {

    private static final long START = 1_800_000_000L;
    private final UUID room = UUID.randomUUID();
    private final Map<String, Watch> live = Map.of(
            CfWatchStore.field("1520B", "Rahul"),
            new Watch(room, Instant.ofEpochSecond(START), Instant.ofEpochSecond(START + 1800)));

    private static CfSubmission sub(long id, long time, String problemIndex, String handle, String verdict) {
        return new CfSubmission(id, 1520, time, new CfProblem(1520, problemIndex, "x", 1400, List.of()),
                new CfAuthor(List.of(new CfMember(handle))), verdict, 7);
    }

    @Test
    void keepsOnlyWatchedHandleOnWatchedProblemInsideTheWindow() {
        List<CfSubmission> newestFirst = List.of(
                sub(6, START + 1900, "B", "rahul", "OK"),           // after the clock ran out
                sub(5, START + 60, "B", "someone_else", "OK"),      // not in the room
                sub(4, START + 50, "C", "rahul", "OK"),             // other problem
                sub(3, START + 40, "B", "RAHUL", "WRONG_ANSWER"),   // handle case doesn't matter
                sub(2, START - 10, "B", "rahul", "OK"));            // before the start

        List<VerdictDetected> found = CfVerdictPoller.match(newestFirst, live);

        assertThat(found).singleElement().satisfies(v -> {
            assertThat(v.submissionId()).isEqualTo(3);
            assertThat(v.roomId()).isEqualTo(room);
            assertThat(v.verdict()).isEqualTo("WRONG_ANSWER");
            assertThat(v.passedTests()).isEqualTo(7);
        });
    }

    @Test
    void skipsSubmissionsStillBeingJudged() {
        List<CfSubmission> newestFirst = List.of(
                sub(9, START + 30, "B", "rahul", "TESTING"),
                sub(8, START + 20, "B", "rahul", null));

        assertThat(CfVerdictPoller.match(newestFirst, live)).isEmpty();
    }

    @Test
    void returnsOldestFirstSoTheEarliestAcceptedWins() {
        List<CfSubmission> newestFirst = List.of(
                sub(12, START + 90, "B", "rahul", "OK"),
                sub(11, START + 80, "B", "rahul", "WRONG_ANSWER"));

        assertThat(CfVerdictPoller.match(newestFirst, live))
                .extracting(VerdictDetected::submissionId).containsExactly(11L, 12L);
    }

    @Test
    void parsesStoredWatchValues() {
        Watch w = CfWatchStore.parse(room + "|" + START + "|" + (START + 60));

        assertThat(w).isEqualTo(new Watch(room, Instant.ofEpochSecond(START), Instant.ofEpochSecond(START + 60)));
        assertThat(CfWatchStore.parse("garbage")).isNull();
        assertThat(CfWatchStore.parse("not-a-uuid|1|2")).isNull();
    }
}
