package dev.codecircle.core.ranked;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "rating_changes")
public class RatingChange {

    public enum Result { WIN, LOSS, DRAW }

    @Embeddable
    public record Key(@Column(name = "room_id") UUID roomId, @Column(name = "user_id") UUID userId) {}

    @EmbeddedId
    private Key key;

    @Column(name = "opponent_id")
    private UUID opponentId;

    @Column(nullable = false, length = 8)
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    private Result result;

    @Column(name = "rating_before", nullable = false)
    private int ratingBefore;

    @Column(name = "rating_after", nullable = false)
    private int ratingAfter;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected RatingChange() {
        // for JPA
    }

    public RatingChange(UUID roomId, UUID userId, UUID opponentId, Result result, int before, int after, Instant at) {
        this.key = new Key(roomId, userId);
        this.opponentId = opponentId;
        this.result = result;
        this.ratingBefore = before;
        this.ratingAfter = after;
        this.createdAt = at;
    }

    public UUID getRoomId() { return key.roomId(); }
    public UUID getUserId() { return key.userId(); }
    public UUID getOpponentId() { return opponentId; }
    public Result getResult() { return result; }
    public int getRatingBefore() { return ratingBefore; }
    public int getRatingAfter() { return ratingAfter; }
    public Instant getCreatedAt() { return createdAt; }
}
