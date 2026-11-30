-- Friend battle options. tags: comma-separated Codeforces tags; a problem matches if it has any of them.
ALTER TABLE rooms ADD COLUMN tags VARCHAR(400) NOT NULL DEFAULT '';
ALTER TABLE rooms ADD COLUMN problem_count INT NOT NULL DEFAULT 1 CHECK (problem_count BETWEEN 1 AND 5);
ALTER TABLE rooms ADD COLUMN allow_spectators BOOLEAN NOT NULL DEFAULT true;

-- Every problem of a battle, easiest first. rooms.problem_* keeps the first one, and a
-- study room's chosen problem lives only there.
CREATE TABLE room_problems (
    room_id       UUID         NOT NULL REFERENCES rooms (id) ON DELETE CASCADE,
    position      INT          NOT NULL,
    contest_id    INT          NOT NULL,
    problem_index VARCHAR(10)  NOT NULL,
    name          VARCHAR(255) NOT NULL,
    rating        INT          NOT NULL,
    PRIMARY KEY (room_id, position)
);

INSERT INTO room_problems (room_id, position, contest_id, problem_index, name, rating)
SELECT id, 0, problem_contest_id, problem_index, problem_name, problem_rating
FROM rooms
WHERE kind = 'BATTLE' AND problem_contest_id IS NOT NULL AND problem_rating IS NOT NULL;

ALTER TABLE room_submissions ADD COLUMN problem_position INT NOT NULL DEFAULT 0;

-- Profile pages: a player's battles and wins.
CREATE INDEX ix_rooms_winner ON rooms (winner_id) WHERE winner_id IS NOT NULL;
CREATE INDEX ix_room_submissions_user ON room_submissions (user_id, submitted_at DESC);

-- One row per pair of users. PENDING until the addressee accepts.
CREATE TABLE friendships (
    requester_id UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    addressee_id UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    status       VARCHAR(10) NOT NULL,                  -- PENDING, ACCEPTED
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (requester_id, addressee_id),
    CHECK (requester_id <> addressee_id)
);

-- A request one way blocks a second row the other way.
CREATE UNIQUE INDEX ux_friendships_pair ON friendships
    (LEAST(requester_id, addressee_id), GREATEST(requester_id, addressee_id));
CREATE INDEX ix_friendships_addressee ON friendships (addressee_id);
