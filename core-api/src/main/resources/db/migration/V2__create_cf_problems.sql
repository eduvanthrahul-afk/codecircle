-- Local copy of the Codeforces problem set, refreshed daily, so rooms can pick
-- problems by rating and tag without calling Codeforces.
CREATE TABLE cf_problems (
    contest_id    INT          NOT NULL,
    problem_index VARCHAR(10)  NOT NULL,
    name          VARCHAR(255) NOT NULL,
    rating        INT,
    tags          TEXT[]       NOT NULL DEFAULT '{}',
    solved_count  INT          NOT NULL DEFAULT 0,
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (contest_id, problem_index)
);

CREATE INDEX ix_cf_problems_rating ON cf_problems (rating) WHERE rating IS NOT NULL;
CREATE INDEX ix_cf_problems_tags   ON cf_problems USING GIN (tags);
