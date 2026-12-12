import { newerSession, validSessionId } from '../../domain/services/sessions.js';
import type { StoredSession } from '../../domain/models/session/stored-session.js';
import type { SessionStore } from '../../application/stores/session-store.js';

export class InMemorySessionStore implements SessionStore {
  private records = new Map<string, StoredSession>();

  async read(id: string): Promise<StoredSession | undefined> {
    return structuredClone(this.records.get(validSessionId(id)));
  }

  async list(): Promise<StoredSession[]> {
    return structuredClone([...this.records.values()]);
  }

  async write(record: StoredSession): Promise<void> {
    const previous = this.records.get(validSessionId(record.id));

    if (!previous || newerSession(record, previous)) {
 this.records.set(record.id, structuredClone(record)); 
}
  }
}
