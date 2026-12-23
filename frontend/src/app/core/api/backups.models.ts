/** A backup group and the groups it depends on, by stable id. */
export interface BackupGroupInfo {
  id: string;
  requires: string[];
}

export interface BackupSettings {
  groups: string[];
  intervalHours: number;
  usePassword: boolean;
  enabled: boolean;
  disabledReason: string | null;
  /** How many automatic backups are kept; past it, each new one replaces the oldest. */
  retention: number;
  lastRunAt: number | null;
  nextRunAt: number | null;
}

export type BackupSettingsDraft = Omit<BackupSettings, 'disabledReason' | 'lastRunAt' | 'nextRunAt'>;

export interface StoredBackup {
  id: string;
  createdAt: number;
  origin: 'MANUAL' | 'AUTOMATIC';
  groups: string[];
  bytes: number;
  encrypted: boolean;
}

export interface BackupOverview {
  groups: BackupGroupInfo[];
  settings: BackupSettings;
  passwordSet: boolean;
  lastFailure: { code: string; at: number } | null;
  backups: StoredBackup[];
  /** The bytes the stored covers take now, which a backup with that group adds. */
  coversBytes: number;
}

export const SECRETS_GROUP = 'secrets';
export const COVERS_GROUP = 'covers';
export const INTERVAL_RANGE = { min: 1, max: 720 } as const;
export const RETENTION_RANGE = { min: 1, max: 365 } as const;
export const DEFAULT_RETENTION = 5;

/**
 * A selection with every dependency kept: any group whose prerequisites are not all selected is removed
 * (unchecking the server library unchecks personal libraries; unchecking "Usuários" unchecks every
 * group kept per account).
 */
export function normalizeGroups(selected: Iterable<string>, groups: readonly BackupGroupInfo[]): string[] {
  let current = new Set(selected);

  for (;;) {
    const next = new Set(
      [...current].filter((id) => (groups.find((group) => group.id === id)?.requires ?? []).every((required) => current.has(required))),
    );

    if (next.size === current.size) {
      return groups.map((group) => group.id).filter((id) => next.has(id));
    }

    current = next;
  }
}

/** True when [group] cannot be checked because a prerequisite is unchecked (its control is disabled). */
export function groupBlocked(group: BackupGroupInfo, selected: readonly string[]): boolean {
  return group.requires.some((required) => !selected.includes(required));
}

/** A selection after toggling [id]: dependents follow a removed group, and a group never goes in without its prerequisites. */
export function toggleGroup(selected: readonly string[], id: string, checked: boolean, groups: readonly BackupGroupInfo[]): string[] {
  const next = checked ? [...selected, id] : selected.filter((value) => value !== id);

  return normalizeGroups(next, groups);
}
