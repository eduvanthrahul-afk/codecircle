package dev.codecircle.core.ranked;

import dev.codecircle.core.ranked.Pairing.Pair;
import dev.codecircle.core.ranked.Pairing.Waiting;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RankedLogicTest {

    // ---- Elo

    @Test
    void evenMatchMovesBothByHalfK() {
        assertThat(Elo.next(1500, 1500, 1, 20)).isEqualTo(1500 + Elo.K_ESTABLISHED / 2);
        assertThat(Elo.next(1500, 1500, 0, 20)).isEqualTo(1500 - Elo.K_ESTABLISHED / 2);
        assertThat(Elo.next(1500, 1500, 0.5, 20)).isEqualTo(1500);
    }

    @Test
    void beatingAStrongerPlayerPaysMore() {
        int upset = Elo.next(1200, 1600, 1, 20) - 1200;
        int expectedWin = Elo.next(1600, 1200, 1, 20) - 1600;
        assertThat(upset).isGreaterThan(expectedWin);
        assertThat(upset).isEqualTo(22);       // 24 * (1 - 0.0909)
        assertThat(expectedWin).isEqualTo(2);  // 24 * (1 - 0.9091)
    }

    @Test
    void newPlayersMoveFasterAndRatingsHaveAFloor() {
        assertThat(Elo.next(1200, 1200, 1, 0) - 1200).isEqualTo(Elo.K_PROVISIONAL / 2);
        assertThat(Elo.next(100, 100, 0, 50)).isEqualTo(Elo.FLOOR);
    }

    // ---- pairing

    private static Waiting w(int rating, long waited) {
        return new Waiting(UUID.randomUUID(), rating, waited);
    }

    @Test
    void windowWidensWithWaitingTimeUpToACap() {
        assertThat(Pairing.window(0)).isEqualTo(100);
        assertThat(Pairing.window(25)).isEqualTo(200);
        assertThat(Pairing.window(10_000)).isEqualTo(Pairing.MAX_WINDOW);
    }

    @Test
    void pairsClosestRatingsWithinWindow() {
        Waiting a = w(1500, 0), b = w(1560, 0), c = w(1520, 0), far = w(2100, 0);

        List<Pair> pairs = Pairing.pair(List.of(a, b, c, far));

        assertThat(pairs).hasSize(1);
        Pair p = pairs.getFirst();
        assertThat(Math.abs(p.a().rating() - p.b().rating())).isLessThanOrEqualTo(40);
    }

    @Test
    void farApartPlayersWaitUntilBothWindowsAreWideEnough() {
        assertThat(Pairing.pair(List.of(w(1200, 120), w(1550, 0)))).isEmpty();   // newcomer's window is 100
        assertThat(Pairing.pair(List.of(w(1200, 120), w(1550, 60)))).hasSize(1); // 350 <= 400 for both
    }

    @Test
    void longestWaitingPlayerChoosesFirst() {
        Waiting veteran = w(1500, 90), close = w(1510, 0), other = w(1505, 0);
        Pair p = Pairing.pair(List.of(close, other, veteran)).getFirst();
        assertThat(p.a()).isEqualTo(veteran);
        assertThat(p.b()).isEqualTo(other);
    }

    // ---- problem difficulty

    @Test
    void problemRangeIsCenteredAndClamped() {
        assertThat(MatchmakingService.range(1449)).containsExactly(1300, 1500);
        assertThat(MatchmakingService.range(500)).containsExactly(800, 1000);
        assertThat(MatchmakingService.range(4000)).containsExactly(3300, 3500);
    }
}
