-- The script updates sources by hand first and turns the scheduled refresh on later, when its first run is due at once.
UPDATE repository_refresh_settings SET interval_hours = NULL;
