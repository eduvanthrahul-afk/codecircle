package dev.codecircle.core.battle;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Payloads of the battle topics in {@link dev.codecircle.core.events.Topics}. */
public final class BattleEvents {

    private BattleEvents() {}

    public record WatchRequested(UUID roomId, String roomCode, int contestId, String problemIndex,
                                 List<String> handles, Instant startedAt, Instant endsAt) {
        public String problemKey() { return contestId + problemIndex; }
    }

    /** problemKey like "1520B"; null in events from before multi-problem rounds (= the room's only problem). */
    public record VerdictDetected(long submissionId, UUID roomId, String handle, String verdict,
                                  int passedTests, Instant submittedAt, String problemKey) {}

    public record MatchFinished(UUID roomId, String roomCode, UUID winnerId, List<UUID> players,
                                Instant finishedAt) {}
}
