package dev.codecircle.core.room;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "rooms")
public class Room {

    public enum Status { WAITING, RUNNING, FINISHED }

    /** BATTLE races on a Codeforces problem; STUDY has a shared editor and whiteboard and never starts. */
    public enum Kind { BATTLE, STUDY }

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Kind kind = Kind.BATTLE;

    /** Study rooms only: while locked, only the host can draw (teaching mode). */
    @Column(name = "whiteboard_locked", nullable = false)
    private boolean whiteboardLocked;

    /** Created by the matchmaker; the only battles that change ratings. */
    @Column(nullable = false)
    private boolean ranked;

    @Column(nullable = false, unique = true, length = 8)
    private String code;

    @Column(name = "host_id", nullable = false)
    private UUID hostId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(name = "min_rating", nullable = false)
    private int minRating;

    @Column(name = "max_rating", nullable = false)
    private int maxRating;

    @Column(name = "duration_minutes", nullable = false)
    private int durationMinutes;

    @Column(name = "problem_contest_id")
    private Integer problemContestId;

    @Column(name = "problem_index", length = 10)
    private String problemIndex;

    @Column(name = "problem_name")
    private String problemName;

    @Column(name = "problem_rating")
    private Integer problemRating;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "ends_at")
    private Instant endsAt;

    @Column(name = "winner_id")
    private UUID winnerId;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** Comma-separated Codeforces tags; empty means any problem. */
    @Column(nullable = false, length = 400)
    private String tags = "";

    @Column(name = "problem_count", nullable = false)
    private int problemCount = 1;

    /** Non-members may watch a running or finished battle. */
    @Column(name = "allow_spectators", nullable = false)
    private boolean allowSpectators = true;

    protected Room() {
        // for JPA
    }

    public Room(String code, UUID hostId, int minRating, int maxRating, int durationMinutes, Instant now) {
        this.id = UUID.randomUUID();
        this.code = code;
        this.hostId = hostId;
        this.status = Status.WAITING;
        this.minRating = minRating;
        this.maxRating = maxRating;
        this.durationMinutes = durationMinutes;
        this.createdAt = now;
    }

    /** A friend battle with options. */
    public static Room battle(String code, UUID hostId, int minRating, int maxRating, int durationMinutes,
                              List<String> tags, int problemCount, boolean allowSpectators, Instant now) {
        Room room = new Room(code, hostId, minRating, maxRating, durationMinutes, now);
        room.tags = String.join(",", tags);
        room.problemCount = problemCount;
        room.allowSpectators = allowSpectators;
        return room;
    }

    public static Room study(String code, UUID hostId, Instant now) {
        Room room = new Room(code, hostId, 800, 3500, 0, now);
        room.kind = Kind.STUDY;
        return room;
    }

    public static Room ranked(String code, UUID hostId, int minRating, int maxRating, int durationMinutes, Instant now) {
        Room room = new Room(code, hostId, minRating, maxRating, durationMinutes, now);
        room.ranked = true;
        return room;
    }

    public void lockWhiteboard(boolean locked) { this.whiteboardLocked = locked; }

    /** @param first the easiest problem of the round; all of them are in room_problems */
    public void start(ProblemPicker.Picked first, Instant now) {
        setProblem(first.contestId(), first.index(), first.name(), first.rating());
        this.startedAt = now;
        this.endsAt = now.plusSeconds(durationMinutes * 60L);
        this.status = Status.RUNNING;
    }

    /** @param winnerId null when the clock ran out with nobody Accepted */
    public void finish(UUID winnerId, Instant now) {
        this.status = Status.FINISHED;
        this.winnerId = winnerId;
        this.finishedAt = now;
    }

    /** Study rooms: the problem everyone is working on, or null to clear it. */
    public void setStudyProblem(ProblemPicker.Picked problem) {
        if (problem == null) {
            setProblem(null, null, null, null);
        } else {
            setProblem(problem.contestId(), problem.index(), problem.name(), problem.rating() == 0 ? null : problem.rating());
        }
    }

    private void setProblem(Integer contestId, String index, String name, Integer rating) {
        this.problemContestId = contestId;
        this.problemIndex = index;
        this.problemName = name;
        this.problemRating = rating;
    }

    public void transferHost(UUID newHost) { this.hostId = newHost; }

    public UUID getId() { return id; }
    public Kind getKind() { return kind; }
    public boolean isWhiteboardLocked() { return whiteboardLocked; }
    public boolean isRanked() { return ranked; }
    public String getCode() { return code; }
    public UUID getHostId() { return hostId; }
    public Status getStatus() { return status; }
    public int getMinRating() { return minRating; }
    public int getMaxRating() { return maxRating; }
    public int getDurationMinutes() { return durationMinutes; }
    public Integer getProblemContestId() { return problemContestId; }
    public String getProblemIndex() { return problemIndex; }
    public String getProblemName() { return problemName; }
    public Integer getProblemRating() { return problemRating; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getEndsAt() { return endsAt; }
    public UUID getWinnerId() { return winnerId; }
    public Instant getFinishedAt() { return finishedAt; }
    public String getProblemKey() { return problemContestId == null ? null : problemContestId + problemIndex; }
    public Instant getCreatedAt() { return createdAt; }
    public int getProblemCount() { return problemCount; }
    public boolean isAllowSpectators() { return allowSpectators; }
    public List<String> getTags() {
        return tags == null || tags.isBlank() ? List.of() : List.of(tags.split(","));
    }
}
