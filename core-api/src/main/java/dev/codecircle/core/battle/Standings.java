package dev.codecircle.core.battle;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Who leads a round: most problems solved, then the earliest time of the last solve
 * (no penalty for wrong tries). With one problem this is simply "first Accepted".
 */
public final class Standings {

    private Standings() {}

    /** One verdict in a round. */
    public record Entry(UUID userId, int problem, boolean accepted, Instant at) {}

    /** solvedAt: per problem position, when the player first got Accepted. */
    public record Row(UUID userId, Map<Integer, Instant> solvedAt, Instant lastSolve) {
        public int solved() { return solvedAt.size(); }
    }

    static final Comparator<Row> ORDER = Comparator.comparingInt(Row::solved).reversed()
            .thenComparing(Row::lastSolve, Comparator.nullsLast(Comparator.naturalOrder()));

    public static List<Row> of(List<Entry> entries) {
        Map<UUID, Map<Integer, Instant>> solved = new LinkedHashMap<>();
        for (Entry e : entries) {
            Map<Integer, Instant> mine = solved.computeIfAbsent(e.userId(), k -> new HashMap<>());
            if (e.accepted()) {
                mine.merge(e.problem(), e.at(), (a, b) -> a.isBefore(b) ? a : b);
            }
        }
        List<Row> rows = new ArrayList<>();
        solved.forEach((user, at) -> rows.add(new Row(user, at,
                at.values().stream().max(Comparator.naturalOrder()).orElse(null))));
        rows.sort(ORDER);
        return rows;
    }

    /**
     * The winner when the clock runs out: nobody if no one solved anything, or if the top two
     * solved as many problems at the same second.
     */
    public static Optional<UUID> winner(List<Entry> entries) {
        List<Row> rows = of(entries);
        if (rows.isEmpty() || rows.getFirst().solved() == 0) {
            return Optional.empty();
        }
        if (rows.size() > 1 && ORDER.compare(rows.get(0), rows.get(1)) == 0) {
            return Optional.empty();
        }
        return Optional.of(rows.getFirst().userId());
    }
}
