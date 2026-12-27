-- Sessions get a public identifier, a lifetime that use never extends, and what their owner sees of them.
CREATE TABLE user_sessions_next (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    public_id TEXT NOT NULL UNIQUE CHECK (length(public_id) BETWEEN 32 AND 36),
    token_hash TEXT NOT NULL UNIQUE CHECK (length(token_hash) = 64),
    user_id INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at INTEGER NOT NULL,
    last_used_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    absolute_expires_at INTEGER NOT NULL,
    client_agent TEXT NULL CHECK (client_agent IS NULL OR length(client_agent) <= 256),
    client_address TEXT NULL CHECK (client_address IS NULL OR length(client_address) <= 45)
);

-- Existing sessions keep working, ending at the latest 90 days after they started.
INSERT INTO user_sessions_next (id, public_id, token_hash, user_id, created_at, last_used_at, expires_at, absolute_expires_at)
SELECT id, lower(hex(randomblob(16))), token_hash, user_id, created_at, last_used_at, expires_at, created_at + 7776000000
FROM user_sessions;

DROP TABLE user_sessions;

ALTER TABLE user_sessions_next RENAME TO user_sessions;

CREATE INDEX user_sessions_user ON user_sessions (user_id);

-- Browsers where an account completed a sign-in: they are spared the lockout others cause to that account.
CREATE TABLE known_devices (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    device_hash TEXT NOT NULL CHECK (length(device_hash) = 64),
    user_id INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at INTEGER NOT NULL,
    last_used_at INTEGER NOT NULL,
    UNIQUE (device_hash, user_id)
);

CREATE INDEX known_devices_user ON known_devices (user_id);

-- The optional second factor: a TOTP secret encrypted like every reversible secret, active once confirmed.
ALTER TABLE users ADD COLUMN second_factor_secret TEXT NULL
    CHECK (second_factor_secret IS NULL OR second_factor_secret LIKE 'v1:%');
ALTER TABLE users ADD COLUMN second_factor_started_at INTEGER NULL;
ALTER TABLE users ADD COLUMN second_factor_confirmed_at INTEGER NULL;
ALTER TABLE users ADD COLUMN second_factor_last_step INTEGER NULL;

-- One-use recovery codes of the second factor, stored only as SHA-256 hashes.
CREATE TABLE user_recovery_codes (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    code_hash TEXT NOT NULL UNIQUE CHECK (length(code_hash) = 64),
    used_at INTEGER NULL
);

CREATE INDEX user_recovery_codes_user ON user_recovery_codes (user_id);
