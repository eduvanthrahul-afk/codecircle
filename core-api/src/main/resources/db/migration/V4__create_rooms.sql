CREATE TABLE rooms (
    id                 UUID PRIMARY KEY,
    code               VARCHAR(8)  NOT NULL UNIQUE,
    host_id            UUID        NOT NULL REFERENCES users (id),
    status             VARCHAR(16) NOT NULL,          -- WAITING, RUNNING, FINISHED
    min_rating         INT         NOT NULL,
    max_rating         INT         NOT NULL,
    duration_minutes   INT         NOT NULL,
    problem_contest_id INT,
    problem_index      VARCHAR(10),
    problem_name       VARCHAR(255),
    problem_rating     INT,
    started_at         TIMESTAMPTZ,
    ends_at            TIMESTAMPTZ,
    winner_id          UUID REFERENCES users (id),
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (min_rating <= max_rating)
);

CREATE INDEX ix_rooms_status_ends ON rooms (status, ends_at);

CREATE TABLE room_members (
    room_id   UUID        NOT NULL REFERENCES rooms (id) ON DELETE CASCADE,
    user_id   UUID        NOT NULL REFERENCES users (id),
    joined_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (room_id, user_id)
);

CREATE INDEX ix_room_members_user ON room_members (user_id);
