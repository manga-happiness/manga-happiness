/**
 * Why a verification ended, published with its terminal state. `NO_LONGER_NEEDED`, `BROWSER_FAILED` and
 * `SERVER_BLOCKED` end in the `CANCELLED` state; the reason tells them apart, and an internal failure never
 * reads as a cancellation. `PAGES_DELIVERED`, in the `RESOLVED` state, means that the site still refuses the server and
 * a solver delivers the source's pages.
 */
export type InterventionEndReason =
  | 'RESOLVED'
  | 'PAGES_DELIVERED'
  | 'EXPIRED'
  | 'NO_LONGER_NEEDED'
  | 'CANCELLED'
  | 'BROWSER_LOST'
  | 'BROWSER_FAILED'
  | 'SERVER_BLOCKED'
  | 'RUNNER_STOPPED';
