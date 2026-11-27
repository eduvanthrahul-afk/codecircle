CREATE TABLE users (
    id             UUID PRIMARY KEY,
    username       VARCHAR(20)  NOT NULL,
    email          VARCHAR(254) NOT NULL,
    password_hash  VARCHAR(100) NOT NULL,
    rating         INT          NOT NULL DEFAULT 1200,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Case-insensitive uniqueness: "Rahul" and "rahul" are the same user.
CREATE UNIQUE INDEX ux_users_username_lower ON users (lower(username));
CREATE UNIQUE INDEX ux_users_email_lower    ON users (lower(email));

-- Leaderboard fallback query when Redis is cold.
CREATE INDEX ix_users_rating ON users (rating DESC);
