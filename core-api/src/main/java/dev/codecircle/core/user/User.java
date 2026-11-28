package dev.codecircle.core.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "users")
public class User {

    public static final int DEFAULT_RATING = 1200;

    @Id
    private UUID id;

    @Column(nullable = false, length = 20)
    private String username;

    @Column(nullable = false, length = 254)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Column(nullable = false)
    private int rating;

    @Column(name = "ranked_games", nullable = false)
    private int rankedGames;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected User() {
        // for JPA
    }

    public User(String username, String email, String passwordHash) {
        this.id = UUID.randomUUID();
        this.username = username;
        this.email = email;
        this.passwordHash = passwordHash;
        this.rating = DEFAULT_RATING;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public String getUsername() { return username; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public int getRating() { return rating; }
    public Instant getCreatedAt() { return createdAt; }

    public void setRating(int rating) { this.rating = rating; }

    public int getRankedGames() { return rankedGames; }

    public void recordRankedGame(int newRating) {
        this.rating = newRating;
        this.rankedGames++;
    }
}
