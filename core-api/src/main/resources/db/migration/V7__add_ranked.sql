-- Ranked 1v1: rooms created by the matchmaker. Only these change ratings.
ALTER TABLE rooms ADD COLUMN ranked BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE users ADD COLUMN ranked_games INT NOT NULL DEFAULT 0;

-- One row per player per ranked match: the rating history, and the idempotency
-- key for the ratings consumer (a redelivered match.finished finds its rows).
CREATE TABLE rating_changes (
    room_id       UUID        NOT NULL REFERENCES rooms (id) ON DELETE CASCADE,
    user_id       UUID        NOT NULL REFERENCES users (id),
    opponent_id   UUID        REFERENCES users (id),
    result        VARCHAR(8)  NOT NULL,                 -- WIN, LOSS, DRAW
    rating_before INT         NOT NULL,
    rating_after  INT         NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (room_id, user_id)
);

CREATE INDEX ix_rating_changes_user ON rating_changes (user_id, created_at DESC);
