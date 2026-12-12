CREATE TABLE challenge_solver_settings_rebuilt (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    max_concurrent INTEGER CHECK (max_concurrent BETWEEN 1 AND 8)
);
INSERT INTO challenge_solver_settings_rebuilt (id, max_concurrent) SELECT id, max_concurrent FROM challenge_solver_settings;
DROP TABLE challenge_solver_settings;
ALTER TABLE challenge_solver_settings_rebuilt RENAME TO challenge_solver_settings;
