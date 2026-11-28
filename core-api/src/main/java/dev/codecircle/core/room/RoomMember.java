package dev.codecircle.core.room;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "room_members")
public class RoomMember {

    @Embeddable
    public record Key(@Column(name = "room_id") UUID roomId,
                      @Column(name = "user_id") UUID userId) implements Serializable {}

    @EmbeddedId
    private Key key;

    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt;

    protected RoomMember() {
        // for JPA
    }

    public RoomMember(UUID roomId, UUID userId, Instant joinedAt) {
        this.key = new Key(roomId, userId);
        this.joinedAt = joinedAt;
    }

    public UUID getRoomId() { return key.roomId(); }
    public UUID getUserId() { return key.userId(); }
    public Instant getJoinedAt() { return joinedAt; }
}
