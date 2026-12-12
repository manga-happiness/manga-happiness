import type { StoredSession } from './stored-session.js';

/** What a session aggregate needs to persist its own snapshots. */
export interface SessionWriter {
  write(record: StoredSession): Promise<void>;
}
