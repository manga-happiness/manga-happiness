import { statusLabel } from './status-label.js';

const reasons = new Set([
  'RESOLVED',
  'EXPIRED',
  'NO_LONGER_NEEDED',
  'CANCELLED',
  'BROWSER_LOST',
  'BROWSER_FAILED',
  'SERVER_BLOCKED',
  'RUNNER_STOPPED',
  'PAGES_DELIVERED',
]);

/** Translation key of the sentence that says why a verification ended; the generic ending when the reason is unknown. */
export const interventionEndText = (reason: string | null | undefined) =>
  reason && reasons.has(reason) ? `interventions.ended.${reason}` : 'interventions.text09';

/** Translation key of the short label of an ended verification: its reason, or its state when the reason is unknown. */
export const interventionEndLabel = (reason: string | null | undefined, state: string) =>
  reason && reasons.has(reason) ? `interventions.endLabel.${reason}` : statusLabel(state);
