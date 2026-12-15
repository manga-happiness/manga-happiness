import { MemorySession } from '../sessions/memory-session.js';
import type { Clock } from '../../application/ports/clock.js';
import type { HttpWire } from '../../application/ports/http-wire.js';

export interface HttpTransportOptions {
  session?: MemorySession;
  clock?: Clock;
  requestsPerSecond?: number;
  maxConcurrent?: number;
  timeoutMs?: number;
  maxRedirects?: number;
  /** Network client that sends each exchange; Node's own `fetch` when absent. */
  wire?: HttpWire;
  /** Observes each response as its headers arrive, including intermediate redirects. */
  onResponse?: (status: number, method: string, origin: string) => void;
}
