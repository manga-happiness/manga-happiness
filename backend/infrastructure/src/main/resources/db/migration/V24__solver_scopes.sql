-- What API each challenge solver speaks and what it is used for. The saved ones keep doing what they did: only an
-- administrator turns the checks of a site on, by choosing the type that passes them.
ALTER TABLE challenge_solvers ADD COLUMN service TEXT NOT NULL DEFAULT 'FLARESOLVERR'
    CHECK (service IN ('TRAWL', 'FLARESOLVERR'));
ALTER TABLE challenge_solvers ADD COLUMN solves_challenges INTEGER NOT NULL DEFAULT 1
    CHECK (solves_challenges IN (0, 1));
ALTER TABLE challenge_solvers ADD COLUMN delivers_pages INTEGER NOT NULL DEFAULT 1
    CHECK (delivers_pages IN (0, 1) AND (delivers_pages = 0 OR solves_challenges = 1));
ALTER TABLE challenge_solvers ADD COLUMN passes_site_checks INTEGER NOT NULL DEFAULT 0
    CHECK (passes_site_checks IN (0, 1) AND (passes_site_checks = 0 OR service = 'TRAWL')
        AND (solves_challenges = 1 OR passes_site_checks = 1));
