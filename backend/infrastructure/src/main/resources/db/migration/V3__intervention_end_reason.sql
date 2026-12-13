-- Why an intervention ended, once its state is terminal: the runner names it (resolved, expired, no longer needed,
-- cancelled, browser lost, browser failed, the site blocks the server) and the backend names the end of a runner
-- generation. Absent for interventions that ended before the reason existed.
ALTER TABLE interventions ADD COLUMN end_reason TEXT;
