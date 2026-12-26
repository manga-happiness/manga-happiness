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
  /** One FlareSolverr, or any solver of its protocol: the short form of `solvers` with a single entry. */
  flareSolverr?: { endpoint: string; networkKey?: string; timeoutMs?: number };
  /** The solvers of the FlareSolverr protocol to try, in order. */
  solvers?: { endpoint: string; name?: string; networkKey?: string; timeoutMs?: number }[];
  /** Lets the first solver that opens a site deliver its pages while the site refuses this machine. Off by default. */
  pageDelivery?: boolean;
}
