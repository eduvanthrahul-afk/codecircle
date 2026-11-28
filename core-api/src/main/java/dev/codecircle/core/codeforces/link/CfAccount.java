package dev.codecircle.core.codeforces.link;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "cf_accounts")
public class CfAccount {

    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Column(nullable = false, length = 24)
    private String handle;

    @Column(name = "cf_rating")
    private Integer cfRating;

    @Column(name = "verified_at", nullable = false)
    private Instant verifiedAt;

    protected CfAccount() {
        // for JPA
    }

    public CfAccount(UUID userId, String handle, Integer cfRating, Instant verifiedAt) {
        this.userId = userId;
        this.handle = handle;
        this.cfRating = cfRating;
        this.verifiedAt = verifiedAt;
    }

    public UUID getUserId() { return userId; }
    public String getHandle() { return handle; }
    public Integer getCfRating() { return cfRating; }
    public Instant getVerifiedAt() { return verifiedAt; }
}
