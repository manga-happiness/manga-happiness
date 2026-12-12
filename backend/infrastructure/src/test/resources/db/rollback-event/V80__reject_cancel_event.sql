CREATE TRIGGER reject_cancel_event BEFORE INSERT ON queue_events
WHEN (SELECT status FROM jobs WHERE external_id = NEW.job_id) = 'CANCELLED'
BEGIN
    SELECT RAISE(ABORT, 'event fixture rejected');
END;
