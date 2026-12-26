-- A server that saved its single FlareSolverr before the ordered list of challenge solvers.
UPDATE runner_settings
SET workers = 3, flaresolverr_url = 'http://flaresolverr:8191/v1', flaresolverr_timeout_seconds = 90
WHERE id = 1;
