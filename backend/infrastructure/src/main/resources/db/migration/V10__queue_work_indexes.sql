-- The download queue looks up its unfinished jobs and the work still in flight on every pass. These
-- indexes keep each pass proportional to the active queue instead of the whole job history.
CREATE INDEX jobs_status ON jobs (status);
CREATE INDEX jobs_with_operation ON jobs (operation_id) WHERE operation_id IS NOT NULL;
CREATE INDEX pages_status ON pages (status, job_id);
