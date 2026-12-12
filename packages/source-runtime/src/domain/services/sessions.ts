import { SourceError } from '@manga-happiness/extractor-sdk';
import type { SessionScope } from '../models/session/session-scope.js';
import type { StoredSession } from '../models/session/stored-session.js';

export const sessionScopeKey = (scope: SessionScope) => JSON.stringify([scope.sourceId, scope.accountId, scope.networkKey]);

export const validSessionId = (id: string) => {
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(id)) {
    throw new SourceError('INVALID_RESPONSE', 'Invalid opaque session identifier');
  }

  return id;
};

export const newerSession = (left: StoredSession, right: StoredSession) =>
  left.state.generation > right.state.generation ||
  (left.state.generation === right.state.generation && left.state.revision >= right.state.revision);
