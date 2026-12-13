/**
 * Why a verification ended, published with its terminal state. `NO_LONGER_NEEDED`, `BROWSER_FAILED` and
 * `SERVER_BLOCKED` end in the `CANCELLED` state; the reason tells them apart, and an internal failure never
 * reads as a cancellation.
 */
export type InterventionEndReason =
  'RESOLVED' | 'EXPIRED' | 'NO_LONGER_NEEDED' | 'CANCELLED' | 'BROWSER_LOST' | 'BROWSER_FAILED' | 'SERVER_BLOCKED' | 'RUNNER_STOPPED';
