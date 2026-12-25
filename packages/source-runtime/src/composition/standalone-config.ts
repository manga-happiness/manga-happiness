import type { JsonValue, SessionCookieInput, SessionIdentity } from '@manga-happiness/extractor-sdk';

export interface StandaloneConfig {
  version: 1;
  sourceId: string;
  /** The language of the source, which its browsers open in. */
  language?: string;
  accountId?: string;
  networkKey?: string;
  sessionId?: string;
  sessionDirectory?: string;
  identity?: SessionIdentity;
  initialCookies?: SessionCookieInput[];
  preferences?: Record<string, JsonValue>;
  requestsPerSecond?: number;
  maxConcurrent?: number;
  timeoutMs?: number;
  pollIntervalMs?: number;
  browser?: {
    executablePath?: string;
    profileDirectory?: string;
    cdpEndpoint?: string;
    headless?: boolean;
  };
  flareSolverr?: { endpoint: string; networkKey?: string; timeoutMs?: number };
}
