-- The challenge solvers in the order they are tried, instead of the single FlareSolverr of the runner settings.
CREATE TABLE challenge_solvers (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    stable_key TEXT NOT NULL UNIQUE,
    position INTEGER NOT NULL UNIQUE,
    name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 80),
    enabled INTEGER NOT NULL CHECK (enabled IN (0, 1)),
    url TEXT NOT NULL CHECK (length(url) BETWEEN 1 AND 2048),
    timeout_seconds INTEGER NOT NULL CHECK (timeout_seconds BETWEEN 10 AND 600)
);

INSERT INTO challenge_solvers (stable_key, position, name, enabled, url, timeout_seconds)
SELECT lower(hex(randomblob(16))), 0, 'FlareSolverr', 1, flaresolverr_url, flaresolverr_timeout_seconds
FROM runner_settings
WHERE flaresolverr_url IS NOT NULL;

ALTER TABLE runner_settings DROP COLUMN flaresolverr_url;
ALTER TABLE runner_settings DROP COLUMN flaresolverr_timeout_seconds;

-- The sources whose pages a solver may deliver when their site refuses the server.
CREATE TABLE source_page_delivery (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    source_id TEXT NOT NULL UNIQUE
);

-- Where the identity of a session comes from and the solver that delivers its pages now; empty for older runners.
ALTER TABLE runtime_sessions ADD COLUMN identity_origin TEXT NULL
    CHECK (identity_origin IS NULL OR identity_origin IN ('SHARED', 'OWN', 'SOLVER'));
ALTER TABLE runtime_sessions ADD COLUMN delivery_solver TEXT NULL;
ALTER TABLE runtime_sessions ADD COLUMN delivery_until INTEGER NULL;
