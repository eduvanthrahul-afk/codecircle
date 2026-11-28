-- Early-access sign-ups from the landing page.
CREATE TABLE waitlist (
    email      VARCHAR(254) PRIMARY KEY,   -- stored lowercased
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
