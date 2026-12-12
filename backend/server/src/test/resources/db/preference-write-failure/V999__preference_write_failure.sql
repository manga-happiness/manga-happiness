-- Refuses turning "Ocultar obras NSFW por padrão" off, so a preferences-page write fails after its language change.
CREATE TRIGGER fixture_refuse_hide_nsfw_change
BEFORE UPDATE OF hide_nsfw ON users
WHEN NEW.hide_nsfw = 0
BEGIN
    SELECT RAISE(ABORT, 'fixture persistence failure');
END;
