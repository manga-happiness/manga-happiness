-- Refuses turning source NSFW propagation off, so a settings-page write fails after its other changes.
CREATE TRIGGER fixture_refuse_nsfw_change
BEFORE UPDATE OF propagate_source_nsfw ON work_classification_settings
WHEN NEW.propagate_source_nsfw = 0
BEGIN
    SELECT RAISE(ABORT, 'fixture persistence failure');
END;
