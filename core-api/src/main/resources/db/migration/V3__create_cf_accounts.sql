-- A CodeCircle user's verified Codeforces handle (at most one each way).
CREATE TABLE cf_accounts (
    user_id     UUID        PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    handle      VARCHAR(24) NOT NULL,
    cf_rating   INT,
    verified_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX ux_cf_accounts_handle_lower ON cf_accounts (lower(handle));
