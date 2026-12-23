import { LucideLoaderCircle, LucideRefreshCw, LucideSearch, LucideTriangleAlert } from '@lucide/angular';
import { Component, DestroyRef, computed, effect, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import type { ImportItem } from '../../../core/api/chapter-import.models.js';
import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import { withoutNsfw } from '../../../core/library/nsfw-filter.js';
import { matchesAnyTitle } from '../../../core/library/folded-title.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { NsfwToggle } from '../../../shared/ui/nsfw-toggle/nsfw-toggle.js';
import { UiBytes } from '../../../shared/presentation/ui-bytes.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import {
  ChapterAssignmentTable,
  type AssignmentNote,
  type AssignmentRow,
  type AssignmentTexts,
} from '../../../shared/ui/chapter-assignment-table/chapter-assignment-table.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ChapterImportSession } from '../data-access/chapter-import-session.js';
import { importStatusLookup } from '../data-access/import-status-lookup.js';
import { layerKey, reasonKey } from '../data-access/import-texts.js';

export type ReviewFilter = 'ALL' | 'PENDING' | 'CONFLICTS' | 'INVALID' | 'ASSIGNED';
export type ItemStatus = 'INVALID' | 'CONFLICT' | 'PENDING' | 'ASSIGNED' | 'UNMARKED';

export const REVIEW_FILTERS: readonly ReviewFilter[] = ['ALL', 'PENDING', 'CONFLICTS', 'INVALID', 'ASSIGNED'];

/** How the review shows an item; the server decides conflicts and validity. */
export function itemStatus(item: ImportItem): ItemStatus {
  if (item.invalidReason) {
    return 'INVALID';
  }

  if (!item.marked) {
    return 'UNMARKED';
  }

  if (item.conflict) {
    return 'CONFLICT';
  }

  return item.assignment?.chapterId || item.assignment?.local ? 'ASSIGNED' : 'PENDING';
}

/** The items a filter shows. */
export function filtered(items: readonly ImportItem[], filter: ReviewFilter): readonly ImportItem[] {
  switch (filter) {
    case 'PENDING':
      return items.filter((item) => itemStatus(item) === 'PENDING');
    case 'CONFLICTS':
      return items.filter((item) => item.conflict);
    case 'INVALID':
      return items.filter((item) => item.invalidReason !== null);
    case 'ASSIGNED':
      return items.filter((item) => itemStatus(item) === 'ASSIGNED');
    default:
      return items;
  }
}

/** Marked items with a chapter, counted by work title, for the confirmation summary. */
export function summary(items: readonly ImportItem[], works: Readonly<Record<string, string>>): { title: string; count: number }[] {
  const counts = new Map<string, number>();

  for (const item of items) {
    const libraryId = item.assignment?.libraryId;

    if (item.marked && libraryId && (item.assignment?.chapterId || item.assignment?.local)) {
      const title = works[libraryId] ?? libraryId;

      counts.set(title, (counts.get(title) ?? 0) + 1);
    }
  }

  return [...counts].map(([title, count]) => ({ title, count })).sort((a, b) => a.title.localeCompare(b.title));
}

/** Translation keys of the review table. */
export const IMPORT_TABLE_TEXTS: AssignmentTexts = {
  caption: 'imports.tableCaption',
  selectVisible: 'imports.selectVisible',
  selectItem: 'imports.selectItem',
  markItem: 'imports.markItem',
  chapterFor: 'imports.chapterFor',
  acceptFor: 'imports.acceptFor',
  accept: 'imports.accept',
  chooseChapter: 'imports.chooseChapter',
  previousVersion: 'imports.previousVersion',
  empty: 'imports.noItems',
  columns: {
    mark: 'imports.columns.import',
    item: 'imports.columns.item',
    status: 'imports.columns.status',
    work: 'imports.columns.work',
    chapter: 'imports.columns.chapter',
  },
  local: {
    choice: 'imports.localChapter.choice',
    listed: 'imports.localChapter.listed',
    number: 'imports.localChapter.number',
    name: 'imports.localChapter.name',
    numberFor: 'imports.localChapter.numberFor',
    nameFor: 'imports.localChapter.nameFor',
    hint: 'imports.localChapter.hint',
  },
};

/** The name a new local chapter starts from: an archive's `ComicInfo.xml` title, else the chapter name read. */
export function localName(item: ImportItem): string {
  const title = item.kind === 'ARCHIVE' ? item.comicTitle?.trim() : '';

  return title || item.chapterName || item.name;
}

/**
 * An import item as a row of the shared assignment table. [title] names a work by its library id;
 * [chapters] lists the chapters of the assigned work.
 */
export function itemRow(
  item: ImportItem,
  title: (libraryId: string) => string,
  chapters: readonly { id: string; name: string; previousVersion: boolean; local: boolean }[],
): AssignmentRow {
  const status = itemStatus(item);
  const statusNotes: AssignmentNote[] = [];

  if (item.invalidReason) {
    statusNotes.push({ key: reasonKey(item.invalidReason) });
  }

  if (item.conflict) {
    statusNotes.push({ key: 'imports.conflictHint' });
  }

  const assignment = item.assignment;
  const chapterNotes: AssignmentNote[] = [];

  if (assignment && item.chapter?.previousVersion) {
    chapterNotes.push({ key: 'imports.previousVersionHint', tone: 'warning' });
  }

  if (assignment && item.chapter?.downloaded) {
    chapterNotes.push({ key: 'imports.alreadyDownloaded', tone: 'muted' });
  }

  const suggested = !assignment && item.suggestedLibraryId && !item.invalidReason ? item.suggestedLibraryId : null;

  return {
    id: item.id,
    name: item.path,
    status: {
      key: `imports.status.${status}`,
      tone: status === 'INVALID' || status === 'CONFLICT' ? 'failed' : status === 'ASSIGNED' ? 'complete' : 'neutral',
    },
    statusNotes,
    marked: item.marked,
    markDisabled: !!item.invalidReason,
    selectable: true,
    work: assignment
      ? { title: title(assignment.libraryId), notes: assignment.origin === 'MANIFEST' ? [{ key: 'imports.byManifest' }] : [] }
      : null,
    suggestion: suggested
      ? {
          label: { key: 'imports.suggested', params: { title: title(suggested) } },
          title: title(suggested),
          notes: item.suggestionLayer ? [{ key: layerKey(item.suggestionLayer) }] : [],
          acceptable: true,
        }
      : null,
    noWork: item.invalidReason ? null : { key: 'imports.noWork' },
    chapters: assignment
      ? chapters.map((chapter) => ({
          id: chapter.id,
          name: chapter.name,
          previousVersion: chapter.previousVersion,
          local: chapter.local,
          lookup: { libraryId: assignment.libraryId, chapterId: chapter.id },
        }))
      : null,
    chapterId: assignment?.chapterId ?? null,
    chosen:
      assignment && item.chapter ? { id: item.chapter.id, name: item.chapter.name, previousVersion: item.chapter.previousVersion } : null,
    local: assignment?.local ?? null,
    // A chapter the source does not list can always become a local one, from what the analysis read.
    localDraft: assignment ? (assignment.local ?? { number: item.number, name: localName(item) }) : null,
    chapterNotes,
    conflict: item.conflict,
    invalid: !!item.invalidReason,
  };
}

/**
 * The review of an analyzed import: a table of items with filters, multiple selection, a work chosen
 * for many items at once, the chapter of each item, suggestions shown apart from assignments and the
 * conflicts the server computed. Confirmation stays off while anything blocks it.
 */
@Component({
  selector: 'app-import-review',
  imports: [
    ChapterStatusFilter,
    NsfwToggle,
    LucideLoaderCircle,
    LucideRefreshCw,
    LucideSearch,
    LucideTriangleAlert,
    RouterLink,
    TranslatePipe,
    ButtonModule,
    UiBytes,
    UiNumber,
    ChapterAssignmentTable,
  ],
  templateUrl: './import-review.html',
  styleUrl: './import-review.scss',
})
export class ImportReview {
  protected readonly imports = inject(ChapterImportSession);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly router = inject(Router);

  protected readonly filters = REVIEW_FILTERS;
  protected readonly filter = signal<ReviewFilter>('ALL');
  private readonly selectedState = signal<ReadonlySet<string>>(new Set());
  protected readonly selected = this.selectedState.asReadonly();
  protected readonly work = signal('');

  protected readonly session = computed(() => this.imports.session());
  protected readonly items = computed(() => this.session()?.items ?? []);
  private readonly statusResults = inject(ChapterStatusResults);
  protected readonly itemStatuses = this.statusResults.list(
    computed(() => filtered(this.items(), this.filter())),
    importStatusLookup,
  );
  protected readonly workStatuses = this.statusResults.list(this.imports.works, (work) => ({ libraryId: work.libraryId }));
  /** Hides NSFW works among the suggested destinations only; items and the chosen work stay. */
  protected readonly nsfw = signal(true);
  /** Narrows the destinations to the works with this text in any of their names. */
  protected readonly workQuery = signal('');
  protected readonly visibleWorks = computed(() =>
    withoutNsfw(
      this.workStatuses
        .matches()
        .filter((entry) => entry.libraryId === this.work() || matchesAnyTitle(this.workQuery(), entry.title, entry.alternativeTitles)),
      this.nsfw(),
      (entry) => entry.nsfw === true,
      (entry) => entry.libraryId === this.work(),
    ),
  );
  protected readonly visible = computed(() => this.itemStatuses.matches());
  protected readonly selection = computed(() => this.items().filter((item) => this.selected().has(item.id)));
  protected readonly summary = computed(() => summary(this.items(), this.session()?.works ?? {}));
  protected readonly blockers = computed(() => this.session()?.blockers ?? []);
  protected readonly counts = computed(() => {
    const items = this.items();

    return Object.fromEntries(REVIEW_FILTERS.map((filter) => [filter, filtered(items, filter).length])) as Record<ReviewFilter, number>;
  });

  protected readonly texts = IMPORT_TABLE_TEXTS;
  protected readonly rows = computed(() => this.visible().map((item) => itemRow(item, (id) => this.title(id), this.chaptersOf(item))));

  constructor() {
    // The chapter lists of the works items point at, so each row can offer them.
    effect(() => {
      for (const item of this.items()) {
        if (item.assignment) {
          this.imports.loadChapters(item.assignment.libraryId);
        }
      }
    });
    // Items that left the session (a new analysis) leave the selection.
    effect(() => {
      const ids = new Set(this.items().map((item) => item.id));
      const current = this.selectedState();

      if ([...current].some((id) => !ids.has(id))) {
        this.selectedState.set(new Set([...current].filter((id) => ids.has(id))));
      }
    });
  }

  protected toggle(id: string, checked: boolean) {
    this.selectedState.update((current) => {
      const next = new Set(current);

      if (checked) {
        next.add(id);
      } else {
        next.delete(id);
      }

      return next;
    });
  }

  protected toggleVisible(checked: boolean) {
    this.selectedState.update((current) => {
      const next = new Set(current);

      for (const item of this.visible()) {
        if (checked) {
          next.add(item.id);
        } else {
          next.delete(item.id);
        }
      }

      return next;
    });
  }

  protected chooseFilter(event: Event) {
    const value = (event.target as HTMLSelectElement).value as ReviewFilter;

    this.filter.set(REVIEW_FILTERS.includes(value) ? value : 'ALL');
  }

  protected chooseWork(event: Event) {
    this.work.set((event.target as HTMLSelectElement).value);
  }

  protected ids(items: readonly ImportItem[]) {
    return items.map((item) => item.id);
  }

  protected assignSelected() {
    const libraryId = this.work();
    const ids = this.ids(this.selection().filter((item) => !item.invalidReason));

    if (libraryId && ids.length) {
      void this.imports.assign(ids, libraryId);
    }
  }

  protected acceptSelected() {
    const ids = this.ids(this.selection().filter((item) => item.suggestedLibraryId && !item.invalidReason));

    if (ids.length) {
      void this.imports.acceptSuggestions(ids);
    }
  }

  protected markSelected(marked: boolean) {
    const ids = this.ids(this.selection().filter((item) => !marked || !item.invalidReason));

    if (ids.length) {
      void this.imports.mark(ids, marked);
    }
  }

  protected clearSelected() {
    const ids = this.ids(this.selection());

    if (ids.length) {
      void this.imports.clear(ids);
    }
  }

  protected chooseChapter(id: string, chapterId: string) {
    const libraryId = this.items().find((item) => item.id === id)?.assignment?.libraryId;

    if (libraryId && chapterId) {
      void this.imports.chooseChapter(id, libraryId, chapterId);
    }
  }

  protected chooseLocal(id: string, local: { number: string | null; name: string }) {
    const libraryId = this.items().find((item) => item.id === id)?.assignment?.libraryId;

    if (libraryId && local.name) {
      void this.imports.chooseLocal(id, libraryId, local);
    }
  }

  /** The item a table row shows, for the item cell. */
  protected itemOf(id: string) {
    return this.items().find((item) => item.id === id);
  }

  protected chaptersOf(item: ImportItem) {
    const libraryId = item.assignment?.libraryId;

    return libraryId ? (this.imports.chapters().get(libraryId) ?? []) : [];
  }

  protected title(libraryId: string | null | undefined) {
    return libraryId ? (this.session()?.works[libraryId] ?? '') : '';
  }

  protected replace(event: Event) {
    void this.imports.replaceExisting((event.target as HTMLInputElement).checked);
  }

  protected async confirm() {
    const session = this.session();

    if (!session || this.blockers().length) {
      return;
    }

    const count = this.summary().reduce((total, entry) => total + entry.count, 0);
    const accepted = await this.confirmation.ask(
      {
        header: 'imports.confirmTitle',
        message: session.replaceExisting ? 'imports.confirmReplaceMessage' : 'imports.confirmMessage',
        params: { count, works: this.summary().length },
        accept: 'imports.confirmAccept',
        reject: 'imports.cancel',
        destructive: session.replaceExisting,
      },
      this.destroyRef,
    );

    // In the queue, the import shows on the queue tab, highlighted.
    if (accepted && (await this.imports.confirm(session.replaceExisting))) {
      void this.router.navigate(['/import/chapters'], { queryParams: { tab: 'queue', highlight: session.id } });
    }
  }
}
