package dev.codecircle.core.battle;

import dev.codecircle.core.battle.Standings.Entry;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StandingsTest {

    private static final Instant T = Instant.parse("2026-11-28T10:00:00Z");
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();

    private static Entry ok(UUID u, int problem, int minute) { return new Entry(u, problem, true, T.plusSeconds(minute * 60L)); }
    private static Entry wa(UUID u, int problem, int minute) { return new Entry(u, problem, false, T.plusSeconds(minute * 60L)); }

    @Test
    void moreSolvedBeatsFaster() {
        var rows = Standings.of(List.of(ok(a, 0, 3), ok(b, 0, 5), ok(b, 1, 20), wa(a, 1, 25)));
        assertThat(rows).extracting(Standings.Row::userId).containsExactly(b, a);
        assertThat(Standings.winner(List.of(ok(a, 0, 3), ok(b, 0, 5), ok(b, 1, 20)))).contains(b);
    }

    @Test
    void sameCountGoesToWhoeverFinishedFirst() {
        assertThat(Standings.winner(List.of(ok(a, 0, 3), ok(a, 1, 30), ok(b, 1, 10), ok(b, 0, 12)))).contains(b);
    }

    @Test
    void repeatedAcceptedOnOneProblemCountsOnceAtItsFirstTime() {
        var rows = Standings.of(List.of(ok(a, 0, 3), ok(a, 0, 9)));
        assertThat(rows.getFirst().solved()).isEqualTo(1);
        assertThat(rows.getFirst().lastSolve()).isEqualTo(T.plusSeconds(180));
    }

    @Test
    void nobodySolvingOrAnExactTieMeansNoWinner() {
        assertThat(Standings.winner(List.of())).isEmpty();
        assertThat(Standings.winner(List.of(wa(a, 0, 3), wa(b, 0, 4)))).isEmpty();
        assertThat(Standings.winner(List.of(ok(a, 0, 3), ok(b, 0, 3), wa(c, 0, 1)))).isEmpty();
    }
}
