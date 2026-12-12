import { randomUUID } from 'node:crypto';
import { mkdir, open, readFile, readdir, rename, unlink } from 'node:fs/promises';
import { join } from 'node:path';
import { SourceError } from '@manga-happiness/extractor-sdk';
import { newerSession, validSessionId } from '../../domain/services/sessions.js';
import type { StoredSession } from '../../domain/models/session/stored-session.js';
import type { SessionStore } from '../../application/stores/session-store.js';

export class AtomicFileSessionStore implements SessionStore {
  private writes = new Map<string, Promise<void>>();

  constructor(readonly directory: string) {}

  async read(id: string): Promise<StoredSession | undefined> {
    try {
      const record = JSON.parse(
        await readFile(join(this.directory, `${validSessionId(id)}.json`), 'utf8'),
      ) as StoredSession;

      if (
        record.version !== 1 ||
        record.id !== id ||
        !record.scope?.sourceId ||
        !record.scope.accountId ||
        !record.scope.networkKey
      ) {
 throw new SourceError('INVALID_RESPONSE', 'Invalid stored session'); 
}

      return record;
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code === 'ENOENT') {
 return undefined; 
}

      throw error;
    }
  }

  async list(): Promise<StoredSession[]> {
    await mkdir(this.directory, { recursive: true, mode: 0o700 });
    const records: StoredSession[] = [];

    for (const file of await readdir(this.directory)) {
      if (!file.endsWith('.json')) {
 continue; 
}

      const record = await this.read(file.slice(0, -5));

      if (record) {
 records.push(record); 
}
    }

    return records;
  }

  async write(record: StoredSession): Promise<void> {
    validSessionId(record.id);
    const snapshot = structuredClone(record);
    const previous = this.writes.get(record.id) ?? Promise.resolve();
    const next = previous
      .catch(() => {})
      .then(async () => {
        await mkdir(this.directory, { recursive: true, mode: 0o700 });
        const existing = await this.read(record.id);

        if (existing && !newerSession(snapshot, existing)) {
 return; 
}

        const temporary = join(this.directory, `${record.id}.${randomUUID()}.tmp`);

        try {
          const file = await open(temporary, 'wx', 0o600);

          try {
            await file.writeFile(JSON.stringify(snapshot));
            await file.sync();
          } finally {
            await file.close();
          }

          await rename(temporary, join(this.directory, `${record.id}.json`));

          if (process.platform !== 'win32') {
            const directory = await open(this.directory, 'r');

            try {
              await directory.sync();
            } finally {
              await directory.close();
            }
          }
        } catch (error) {
          await unlink(temporary).catch(() => {});

          throw error;
        }
      });

    this.writes.set(record.id, next);

    try {
      await next;
    } finally {
      if (this.writes.get(record.id) === next) {
 this.writes.delete(record.id); 
}
    }
  }
}
