import type { InterventionEndReason } from './intervention-end-reason.js';
import type { InterventionState } from './intervention-state.js';

/** Safe public summary; never contains browser endpoints, private URLs or cookies. */
export interface InterventionSnapshot {
  id: string;
  sessionId: string;
  sourceId: string;
  origin: string;
  reason: string;
  generation: number;
  operationIds: string[];
  state: InterventionState;
  revision: number;
  createdAt: number;
  updatedAt: number;
  expiresAt: number;
  lastError?: string;
  resultAvailable?: boolean;
  sessionValidated?: boolean;
  browserAvailable?: boolean;
  /** Why the verification ended; present once its state is terminal. */
  endReason?: InterventionEndReason;
}
