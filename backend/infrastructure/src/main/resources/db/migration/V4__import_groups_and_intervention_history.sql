ALTER TABLE mihon_import_works ADD COLUMN review_group INTEGER;
ALTER TABLE interventions ADD COLUMN dismissed INTEGER NOT NULL DEFAULT 0;
