package dev.codecircle.core.battle;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "room_submissions")
public class RoomSubmission {

    /** The Codeforces submission id. */
    @Id
    private long id;

    @Column(name = "room_id", nullable = false)
    private UUID roomId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(nullable = false, length = 32)
    private String verdict;

    @Column(name = "passed_tests", nullable = false)
    private int passedTests;

    @Column(name = "submitted_at", nullable = false)
    private Instant submittedAt;

    /** Which problem of the round (0 = the first and easiest). */
    @Column(name = "problem_position", nullable = false)
    private int problemPosition;

    protected RoomSubmission() {
        // for JPA
    }

    public RoomSubmission(long id, UUID roomId, UUID userId, String verdict, int passedTests, Instant submittedAt) {
        this(id, roomId, userId, verdict, passedTests, submittedAt, 0);
    }

    public RoomSubmission(long id, UUID roomId, UUID userId, String verdict, int passedTests, Instant submittedAt,
                          int problemPosition) {
        this.problemPosition = problemPosition;
        this.id = id;
        this.roomId = roomId;
        this.userId = userId;
        this.verdict = verdict;
        this.passedTests = passedTests;
        this.submittedAt = submittedAt;
    }

    public long getId() { return id; }
    public UUID getRoomId() { return roomId; }
    public UUID getUserId() { return userId; }
    public String getVerdict() { return verdict; }
    public int getPassedTests() { return passedTests; }
    public Instant getSubmittedAt() { return submittedAt; }
    public int getProblemPosition() { return problemPosition; }
}
