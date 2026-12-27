export type RestoreStep = 'FILE' | 'ANALYSIS' | 'SOURCES' | 'WORKS' | 'DOWNLOADS' | 'CONFIRM' | 'APPLYING' | 'REPORT';

/**
 * The steps the wizard shows: the server's steps plus the backup summary, which is the file step once
 * the file arrived (its details and, when it has one, the password).
 */
export type WizardStep = RestoreStep | 'SUMMARY';

export const RESTORE_STEPS: readonly WizardStep[] = ['FILE', 'SUMMARY', 'ANALYSIS', 'SOURCES', 'WORKS', 'DOWNLOADS', 'CONFIRM', 'REPORT'];

export interface RestoreHeader {
  createdAt: number;
  origin: string;
  groups: string[];
  encrypted: boolean;
  applicationVersion: string;
  schemaVersion: string;
}

export interface RestoreSource {
  sourceId: string;
  repositoryUrl: string | null;
  backupVersion: string;
  offeredVersion: string | null;
  installedVersion: string | null;
  state: 'PENDING' | 'INSTALLING' | 'INSTALLED' | 'FAILED';
  reason: string | null;
}

export interface RestoreChapter {
  chapterId: string;
  name: string;
  number: string | null;
}

export interface RestoreWork {
  libraryId: string;
  title: string;
  sourceId: string | null;
  mangaId: string | null;
  selected: boolean;
  targetSourceId: string | null;
  targetMangaId: string | null;
  targetTitle: string | null;
  chapters: RestoreChapter[];
}

export interface RestoreOutput {
  jobId: string;
  name: string;
  sourceId: string | null;
  mangaId: string | null;
  chapterId: string | null;
  number: string | null;
  state: 'LINKED' | 'ADOPTED' | 'ASSIGNED' | 'PENDING' | 'DELETE';
  reason: string | null;
  libraryId: string | null;
  targetChapterId: string | null;
  suggestedLibraryId: string | null;
  suggestedChapterId: string | null;
}

/** The restorer's choices: keep their own account (and which account groups keep its rows), keep current secrets, uninstall unlisted sources. */
export interface RestoreOptions {
  keepAccount: boolean;
  keptAccountGroups: string[];
  keepSecrets: boolean;
  uninstallUnlisted: boolean;
}

/** The restoring administrator's account against the file. */
export interface RestoreAccount {
  inFile: boolean;
  /** Another account of the file has the same username; keeping the own account is impossible. */
  conflict: boolean;
}

/** What applying removes outside the replaced groups, per kept group, and the sessions that end. */
export interface RestoreImpact {
  removed: Record<string, number>;
  sessionsEnding: number;
  /** False when no enabled administrator would be left; applying is refused. */
  administrator: boolean;
  /** Default server categories applying drops for lack of a restored category with their name. */
  serverDefaultsDiscarded: string[];
  /** Default personal categories dropped the same way, as `username: name`. */
  personalDefaultsDiscarded: string[];
}

export interface RestoreSession {
  id: string;
  step: RestoreStep;
  keepDownloads: boolean;
  createdAt: number;
  header: RestoreHeader | null;
  counts: Record<string, number>;
  pending: string[];
  sources: RestoreSource[];
  works: RestoreWork[];
  outputs: RestoreOutput[];
  deletions: number | null;
  account: RestoreAccount | null;
  options: RestoreOptions;
  impact: RestoreImpact | null;
}

export interface RestoreReport {
  appliedAt: number;
  sourcesInstalled: string[];
  sourcesFailed: RestoreSource[];
  worksRestored: string[];
  worksSkipped: string[];
  unmatchedProgress: string[];
  downloadsLinked: number;
  downloadsDeleted: number;
  pending: string[];
  undone: boolean;
  groupsReplaced: string[];
  groupsKept: string[];
  removed: Record<string, number>;
  sessionsEnded: number;
  sourcesUninstalled: string[];
  serverDefaultsDiscarded: string[];
  personalDefaultsDiscarded: string[];
}

export interface RestoreOverview {
  session: RestoreSession | null;
  report: RestoreReport | null;
  undoAvailable: boolean;
}

/** The wizard step a session shows: the file step becomes the backup summary once the file arrived. */
export function visibleStep(session: RestoreSession | null): WizardStep {
  if (session?.step === 'FILE' && session.header) {
    return 'SUMMARY';
  }

  return session?.step ?? 'FILE';
}

/** Every backup group, in the order the server declares them. */
export const BACKUP_GROUP_IDS: readonly string[] = [
  'settings',
  'sources',
  'server-library',
  'server-default-categories',
  'personal-libraries',
  'personal-default-categories',
  'users',
  'reading',
  'trackers',
  'webhooks',
  'reading-api-keys',
  'download-records',
  'secrets',
];

/** The groups kept per account, which need "Usuários". */
export const ACCOUNT_GROUP_IDS: readonly string[] = [
  'personal-libraries',
  'personal-default-categories',
  'reading',
  'trackers',
  'webhooks',
  'reading-api-keys',
];

/** True when the file of [session] has the server library or download records, so its downloads are reviewed. */
export function reviewsDownloads(session: RestoreSession | null): boolean {
  const groups = session?.header?.groups ?? [];

  return groups.includes('server-library') || groups.includes('download-records');
}

/** The steps a session goes through: sources, works and downloads only with their groups (downloads also with "Manter downloads"). */
export function stepsOf(session: RestoreSession | null): WizardStep[] {
  const groups = session?.header?.groups;

  if (!groups) {
    return [...RESTORE_STEPS];
  }

  return RESTORE_STEPS.filter((step) => {
    switch (step) {
      case 'SOURCES':
        return groups.includes('sources');
      case 'WORKS':
        return groups.includes('server-library');
      case 'DOWNLOADS':
        return reviewsDownloads(session) && !!session?.keepDownloads;
      default:
        return true;
    }
  });
}

/**
 * Translation of a pending restore item: a fixed kind (`trackers`, `webhooks`...), or the second
 * factor of one account (`second-factor:<username>`), turned off because its secret did not stay.
 */
export function pendingItemMessage(item: string): { key: string; params?: Record<string, unknown> } {
  const secondFactor = 'second-factor:';

  if (item.startsWith(secondFactor)) {
    return { key: 'restore.pending.second-factor', params: { username: item.slice(secondFactor.length) } };
  }

  return { key: `restore.pending.${item}` };
}
