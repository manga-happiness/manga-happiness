import type { SerializedSession } from '@manga-happiness/extractor-sdk';
import type { AddressFamily } from './address-family.js';
import type { SessionScope } from './session-scope.js';
import type { SessionStatus } from './session-status.js';

export interface StoredSession {
  version: 1;
  id: string;
  scope: SessionScope;
  state: SerializedSession;
  status: SessionStatus;
  /** Absent while the system chooses the IP family of the session's requests. */
  addressFamily?: AddressFamily;
  /** Present while the User-Agent is that of a solver's solution: the one the session had before and returns to. */
  replacedUserAgent?: string;
  updatedAt: number;
}
