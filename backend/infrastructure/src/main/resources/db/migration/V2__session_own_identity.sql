-- Whether a source session uses a User-Agent of its own instead of the one it shares with FlareSolverr and the
-- challenge browser, and so skips FlareSolverr. Only the flag: User-Agents stay in the runtime volume.
ALTER TABLE runtime_sessions ADD COLUMN own_identity INTEGER NOT NULL DEFAULT 0 CHECK (own_identity IN (0, 1));
