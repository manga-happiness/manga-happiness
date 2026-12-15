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
  updatedAt: number;
}
