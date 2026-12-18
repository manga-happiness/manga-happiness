import type { ImportItem, ImportSession } from '../../../core/api/chapter-import.models.js';

/** How many of a kind the import already handled, out of how many it will handle. */
export interface ImportCount {
  done: number;
  total: number;
}

/** The chapters of one work an import handled, out of the chapters it brings to that work. */
export interface WorkProgress extends ImportCount {
  /** Library ID of the work, or null for items without one. */
  libraryId: string | null;
}

/** The progress of an import being applied, as the confirmation step shows it. */
export interface ImportProgress {
  works: ImportCount;
  chapters: ImportCount;
  /** Each work with its own chapter count, in the order the import handles them. */
  perWork: WorkProgress[];
  /** Library ID of the work the import is handling now, if any is left. */
  currentLibraryId: string | null;
}

/** Whether the server imports this item: only valid marked items become downloaded chapters. */
const imported = (item: ImportItem) => item.marked && item.invalidReason === null;

/** The work an item goes into; an item without one counts as a work of its own. */
const workOf = (item: ImportItem) => item.assignment?.libraryId ?? `item:${item.id}`;

/** A percentage of a count, 0 for an empty one. */
export const percentOf = (count: ImportCount) => (count.total > 0 ? Math.min(100, Math.round((count.done / count.total) * 100)) : 0);

/**
 * The progress of an applied import, from the results the server records item by item: a chapter
 * is done once it has a result, whatever the outcome, and a work once all its chapters are. Items
 * left unmarked or invalid are never imported, so they count for neither.
 */
export function importProgress(session: Pick<ImportSession, 'items'>): ImportProgress {
  const items = session.items.filter(imported).sort((left, right) => left.position - right.position);
  const pending = new Map<string, number>();

  for (const item of items) {
    pending.set(workOf(item), (pending.get(workOf(item)) ?? 0) + (item.result ? 0 : 1));
  }

  const next = items.find((item) => !item.result);
  const perWork = new Map<string, WorkProgress>();

  for (const item of items) {
    const key = workOf(item);
    const entry = perWork.get(key) ?? { libraryId: item.assignment?.libraryId ?? null, done: 0, total: 0 };

    entry.total++;
    entry.done += item.result ? 1 : 0;
    perWork.set(key, entry);
  }

  return {
    perWork: [...perWork.values()],
    works: { done: [...pending.values()].filter((left) => left === 0).length, total: pending.size },
    chapters: { done: items.filter((item) => item.result).length, total: items.length },
    currentLibraryId: next?.assignment?.libraryId ?? null,
  };
}
