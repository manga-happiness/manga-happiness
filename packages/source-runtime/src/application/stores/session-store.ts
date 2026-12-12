import type { SessionWriter } from '../../domain/models/session/session-writer.js';
import type { StoredSession } from '../../domain/models/session/stored-session.js';

export interface SessionStore extends SessionWriter {
  read(id: string): Promise<StoredSession | undefined>;
  list(): Promise<StoredSession[]>;
  write(record: StoredSession): Promise<void>;
}
