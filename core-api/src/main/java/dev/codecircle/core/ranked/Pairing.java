package dev.codecircle.core.ranked;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Pairs queued players by rating. A player only accepts opponents within their window,
 * and the window widens the longer they wait, so nobody waits forever in a quiet queue.
 */
public final class Pairing {

    private Pairing() {}

    public static final int BASE_WINDOW = 100;
    public static final int WIDEN_BY = 50;
    public static final int WIDEN_EVERY_SECONDS = 10;
    public static final int MAX_WINDOW = 600;

    public record Waiting(UUID userId, int rating, long waitedSeconds) {}

    public record Pair(Waiting a, Waiting b) {}

    public static int window(long waitedSeconds) {
        return (int) Math.min(MAX_WINDOW, BASE_WINDOW + WIDEN_BY * (waitedSeconds / WIDEN_EVERY_SECONDS));
    }

    /**
     * Longest-waiting players pick first, each taking the closest-rated opponent that both
     * of them would accept.
     */
    public static List<Pair> pair(List<Waiting> queue) {
        List<Waiting> byWait = new ArrayList<>(queue);
        byWait.sort(Comparator.comparingLong(Waiting::waitedSeconds).reversed()
                .thenComparing(w -> w.userId().toString()));
        Set<UUID> taken = new HashSet<>();
        List<Pair> pairs = new ArrayList<>();
        for (Waiting a : byWait) {
            if (taken.contains(a.userId())) continue;
            Waiting best = null;
            for (Waiting b : byWait) {
                if (b == a || taken.contains(b.userId())) continue;
                int diff = Math.abs(a.rating() - b.rating());
                if (diff > window(a.waitedSeconds()) || diff > window(b.waitedSeconds())) continue;
                if (best == null || diff < Math.abs(a.rating() - best.rating())) best = b;
            }
            if (best != null) {
                taken.add(a.userId());
                taken.add(best.userId());
                pairs.add(new Pair(a, best));
            }
        }
        return pairs;
    }
}
