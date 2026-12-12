/** How the server follows runner releases. */
export type RunnerUpdatePolicy = 'OFF' | 'NOTIFY' | 'AUTOMATIC';

export const RUNNER_UPDATE_POLICIES: readonly RunnerUpdatePolicy[] = ['OFF', 'NOTIFY', 'AUTOMATIC'];

/** Runner settings as saved; [recycleMegabytes] and [flareSolverrUrl] null turn those features off. */
export interface RunnerSettingsDraft {
  idleMinutes: number;
  recycleMegabytes: number | null;
  workers: number;
  solverIdleMinutes: number;
  flareSolverrUrl: string | null;
  flareSolverrTimeoutSeconds: number;
  imageOverflowEnabled: boolean;
  imageOverflowQuotaMegabytes: number;
  stalledClientSeconds: number;
  updatePolicy: RunnerUpdatePolicy;
  /** Online images a reader transfers at the same time. */
  onlineImagesPerReading: number;
}

/** Where the shared User-Agent came from. */
export type BrowserUserAgentOrigin = 'FLARESOLVERR' | 'BROWSER' | 'IMAGE';

/** Saved settings with the workers in use, the processors available now and the shared User-Agent. */
export interface RunnerSettings extends RunnerSettingsDraft {
  workersInUse: number;
  maxWorkers: number;
  /** The User-Agent sources share with FlareSolverr and the verification browser; null while unknown. */
  browserUserAgent: string | null;
  browserUserAgentOrigin: BrowserUserAgentOrigin | null;
}

/** Limits the server enforces, mirrored for immediate validation. */
export const RUNNER_LIMITS = {
  idleMinutes: { min: 0, max: 1440 },
  recycleMegabytes: { min: 128, max: 65536 },
  solverIdleMinutes: { min: 1, max: 1440 },
  flareSolverrTimeoutSeconds: { min: 10, max: 600 },
  imageOverflowQuotaMegabytes: { min: 16, max: 65536 },
  stalledClientSeconds: { min: 10, max: 3600 },
  onlineImagesPerReading: { min: 1, max: 10 },
} as const;

/** Online images a browser on HTTP/1.1 transfers at most, whatever the setting. */
export const HTTP1_ONLINE_IMAGES = 4;

export type RunnerProcessState = 'STOPPED' | 'STARTING' | 'READY' | 'DRAINING' | 'BACKOFF';

/** Public state of the runner process. */
export interface RunnerProcess {
  state: RunnerProcessState;
  generation: number | null;
  version: string | null;
  /** Whether the running version is a downloaded release rather than the bundled runner. */
  release: boolean;
  residentBytes: number | null;
  activeOperations: number;
  lastEnd: string | null;
  failure: string | null;
}

/** A published release found by the last check; [reason] is a stable code when it is not eligible. */
export interface RunnerOffer {
  version: string;
  eligible: boolean;
  reason: string | null;
  sourceId: string | null;
  sourceName: string | null;
  required: string | null;
  downloaded: boolean;
  active: boolean;
  newer: boolean;
}

export interface RunnerRejected {
  version: string;
  reason: string | null;
  rejectedAt: number | null;
}

/** Runner versions: [activeVersion] null is the bundled runner; [unavailable] says why updates cannot work. */
export interface RunnerReleases {
  unavailable: string | null;
  bundledVersion: string | null;
  activeVersion: string | null;
  previous: boolean;
  previousVersion: string | null;
  lastCheckAt: number | null;
  lastCheckError: string | null;
  update: string | null;
  offers: RunnerOffer[];
  rejected: RunnerRejected[];
}

export interface RunnerStatus {
  process: RunnerProcess;
  releases: RunnerReleases;
}

export interface RunnerRestart {
  operations: number;
}
