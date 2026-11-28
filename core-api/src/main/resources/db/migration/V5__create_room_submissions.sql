ALTER TABLE rooms ADD COLUMN finished_at TIMESTAMPTZ;

-- Every final verdict a player got on the room's problem during the battle.
CREATE TABLE room_submissions (
    id           BIGINT PRIMARY KEY,                 -- the Codeforces submission id, so redeliveries are no-ops
    room_id      UUID        NOT NULL REFERENCES rooms (id) ON DELETE CASCADE,
    user_id      UUID        NOT NULL REFERENCES users (id),
    verdict      VARCHAR(32) NOT NULL,
    passed_tests INT         NOT NULL,
    submitted_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_room_submissions_room ON room_submissions (room_id, submitted_at);
