import type { Job } from './downloads.models.js';

export interface Session {
  id: string;
  sourceId: string;
  generation: number;
  revision: number;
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
}

/** Public projection published by the application API and the `snapshot` SSE event. */
export interface Snapshot {
  cursor: number;
  jobs: Job[];
  sessions: Session[];
  interventions: Intervention[];
}

export interface Identity {
  userAgent: string;
  policy: 'fixed';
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
