import type { Job } from './downloads.models.js';

export interface Session {
  id: string;
  sourceId: string;
  generation: number;
  revision: number;
  /** The source uses a User-Agent of its own instead of the shared one, and skips the challenge solvers. */
  ownUserAgent?: boolean;
  /** Where the User-Agent comes from; null for a runner that does not tell it. */
  userAgentOrigin?: 'SHARED' | 'OWN' | 'SOLVER' | null;
  /** The solver that delivers the source's pages while its site refuses the server, until `until` (epoch milliseconds). */
  pageDelivery?: { solver: string; until: number } | null;
}

/** Whether a solver may deliver the pages of a source, and whether the active runner can (null while it is stopped). */
export interface SourcePageDelivery {
  allowed: boolean;
  supported: boolean | null;
}

export interface Intervention {
  id: string;
  sourceId: string;
  sessionId: string;
  state: string;
  reason: string;
  revision: number;
  updatedAt: number;
  browserAvailable: boolean;
  /** Why the verification ended, once its state is terminal. */
  endReason?: string | null;
}

/** Public projection published by the application API and the `snapshot` SSE event. */
export interface Snapshot {
  cursor: number;
  jobs: Job[];
  sessions: Session[];
  interventions: Intervention[];
}

/** A source's access identity: a User-Agent of its own (absent to share the verification browser's) and initial cookies. */
export interface Identity {
  userAgent?: string;
  cookies: { url: string; cookie: string }[];
}

export interface InterventionAccess {
  url: string;
  expiresAt: number;
}

/** Simultaneous automatic challenge resolutions shared by every source (1..8). */
export interface ChallengeSolverSettings {
  maxConcurrent: number;
}

export const CHALLENGE_SOLVER_MAX = 8;

/** Whether the source runner is the version this application expects. */
export interface RuntimeCompatibility {
  state: 'COMPATIBLE' | 'STOPPED' | 'INCOMPATIBLE' | 'UNAVAILABLE';
  code?: string | null;
}
