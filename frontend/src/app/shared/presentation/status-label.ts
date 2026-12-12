const statuses = new Set([
  'QUEUED',
  'FETCHING_PAGES',
  'DOWNLOADING',
  'WAITING_FOR_HUMAN',
  'WAITING_FOR_BROWSER',
  'AUTO_SOLVING',
  'VALIDATING',
  'ACTIVE',
  'PAUSED',
  'PROCESSING',
  'COMPLETED',
  'COMPLETED_WITH_WARNING',
  'FAILED',
  'CANCELLED',
  'RESOLVED',
  'EXPIRED',
  'BROWSER_LOST',
]);

/** Translation key for a public job, session or intervention status. */
export const statusLabel = (value: string) => (statuses.has(value) ? `statuses.${value}` : 'statuses.unknown');
