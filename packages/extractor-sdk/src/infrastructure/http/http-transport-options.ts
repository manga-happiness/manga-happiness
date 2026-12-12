import { MemorySession } from '../sessions/memory-session.js';
import type { Clock } from '../../application/ports/clock.js';

export interface HttpTransportOptions {
  session?: MemorySession;
  clock?: Clock;
  requestsPerSecond?: number;
  maxConcurrent?: number;
  timeoutMs?: number;
  maxRedirects?: number;
  fetch?: typeof globalThis.fetch;
}
