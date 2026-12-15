-- Refuses turning "Ocultar obras NSFW por padrão" off, so a preferences-page write fails after its language change.
CREATE TRIGGER fixture_refuse_interface_language_change
BEFORE UPDATE OF language ON users
WHEN NEW.language = 'en-us'
BEGIN
    SELECT RAISE(ABORT, 'fixture persistence failure');
END;
