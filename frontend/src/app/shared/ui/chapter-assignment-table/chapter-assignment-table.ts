import { LucideCheck } from '@lucide/angular';
import { NgTemplateOutlet } from '@angular/common';
import { Component, computed, inject, input, output, type TemplateRef } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { StatusLookup } from '../../../core/api/chapter-status.models.js';
import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import { ChapterStatusFilter } from '../chapter-status-filter/chapter-status-filter.js';
import { LocalChapterBadge } from '../local-chapter-badge/local-chapter-badge.js';

/** A translated line under a cell, with its parameters; `warning` and `muted` set its style. */
export interface AssignmentNote {
  key: string;
  params?: Record<string, unknown>;
  tone?: 'warning' | 'muted' | 'plain';
}

/** A chapter a row can be assigned to. */
export interface AssignmentChapter {
  id: string;
  name: string;
  /** A version a repost replaced; shown with the translated "previous version" label. */
  previousVersion?: boolean;
  /** A local chapter an earlier import created; shown with the translated "local" label. */
  local?: boolean;
  lookup?: StatusLookup | null;
}

/** A local chapter: the number displayed (null without one) and the name. */
export interface AssignmentLocal {
  number: string | null;
  name: string;
}

/** The value of the chapter choice that stands for a new local chapter. */
export const LOCAL_CHOICE = '\u0000local';

/**
 * One row of the table, already decided by its screen: the status (with a tone that is never the
 * only signal, the text always says it), the work it is assigned to or the suggestion offered apart
 * from it, and the chapters it can take.
 */
export interface AssignmentRow {
  id: string;
  /** The name used in the accessible names of the row's controls. */
  name: string;
  status: { key: string; tone: 'complete' | 'failed' | 'neutral' };
  statusNotes: readonly AssignmentNote[];
  /** Null leaves the row without the "include" checkbox (screens without that column). */
  marked: boolean | null;
  markDisabled: boolean;
  /** False keeps the row out of the selection. */
  selectable: boolean;
  work: { title: string; notes: readonly AssignmentNote[] } | null;
  /** A suggestion shown apart from an assignment: its translated [label], the [title] used in accessible names. */
  suggestion: { label: AssignmentNote; title: string; notes: readonly AssignmentNote[]; acceptable: boolean } | null;
  /** What the work column says when there is neither a work nor a suggestion. */
  noWork: AssignmentNote | null;
  /** Null leaves the chapter column empty; a list shows the chapter choice. */
  chapters: readonly AssignmentChapter[] | null;
  chapterId: string | null;
  /** The chosen chapter, shown when the list does not hold it yet (still loading). */
  chosen: AssignmentChapter | null;
  /** The new local chapter the row is assigned to, instead of [chapterId]. */
  local?: AssignmentLocal | null;
  /** What choosing a new local chapter starts from; without it the choice is not offered. */
  localDraft?: AssignmentLocal | null;
  chapterNotes: readonly AssignmentNote[];
  conflict: boolean;
  invalid: boolean;
}

/** Translation keys of a screen's table. Accessible names receive `name`, and `title` for suggestions. */
export interface AssignmentTexts {
  caption: string;
  selectVisible: string;
  selectItem: string;
  markItem: string;
  chapterFor: string;
  acceptFor: string;
  accept: string;
  chooseChapter: string;
  previousVersion: string;
  empty: string;
  columns: { mark: string; item: string; status: string; work: string; chapter: string };
  /** Texts of local chapters, for screens that offer them: the choice, a listed one, the fields. */
  local?: { choice: string; listed: string; number: string; name: string; numberFor: string; nameFor: string; hint: string };
}

/**
 * The chapter assignment table shared by the chapter import review and the restore downloads step:
 * selection of rows for batch actions, an optional "include" column, the status with its reasons,
 * the assigned work or a suggestion shown apart from it (with its own accept button) and the chapter
 * of each row. The screen owns the data and the actions; the table only presents and reports.
 * The item cell is the screen's own template, which receives the row id.
 */
@Component({
  selector: 'app-chapter-assignment-table',
  imports: [LucideCheck, NgTemplateOutlet, TranslatePipe, ChapterStatusFilter, LocalChapterBadge],
  templateUrl: './chapter-assignment-table.html',
  styleUrl: './chapter-assignment-table.scss',
})
export class ChapterAssignmentTable {
  readonly rows = input.required<readonly AssignmentRow[]>();
  readonly selected = input.required<ReadonlySet<string>>();
  readonly texts = input.required<AssignmentTexts>();
  readonly busy = input(false);
  /** Shows the "include" column. */
  readonly markable = input(false);
  readonly item = input.required<TemplateRef<{ $implicit: string }>>();

  readonly selectRow = output<{ id: string; checked: boolean }>();
  readonly selectAll = output<boolean>();
  readonly mark = output<{ id: string; marked: boolean }>();
  readonly accept = output<string>();
  readonly chooseChapter = output<{ id: string; chapterId: string }>();
  readonly chooseLocal = output<{ id: string; local: AssignmentLocal }>();

  protected readonly localChoice = LOCAL_CHOICE;

  protected readonly chapterChoices = computed(() => this.rows().flatMap((row) => row.chapters ?? []));
  protected readonly statuses = inject(ChapterStatusResults).list(this.chapterChoices, (chapter) => chapter.lookup ?? null);
  protected readonly visibleChapters = computed(() => new Set(this.statuses.matches()));
  protected readonly selectable = computed(() => this.rows().filter((row) => row.selectable));
  protected readonly allSelected = computed(
    () => this.selectable().length > 0 && this.selectable().every((row) => this.selected().has(row.id)),
  );
  protected readonly columns = computed(() => (this.markable() ? 6 : 5));

  protected chapter(row: AssignmentRow, event: Event) {
    const chapterId = (event.target as HTMLSelectElement).value;

    if (chapterId === LOCAL_CHOICE) {
      const local = row.local ?? row.localDraft;

      if (local) {
        this.chooseLocal.emit({ id: row.id, local });
      }
    } else if (chapterId) {
      this.chooseChapter.emit({ id: row.id, chapterId });
    }
  }

  /**
   * Saves the number and name of the row's local chapter once one of them changed. A blank name keeps
   * the saved one; a blank number means the chapter has none.
   */
  protected saveLocal(row: AssignmentRow, number: HTMLInputElement, name: HTMLInputElement) {
    const current = row.local;
    const written = name.value.trim();

    if (!current) {
      return;
    }

    if (!written) {
      name.value = current.name;

      return;
    }

    const local = { number: number.value.trim() || null, name: written };

    if (local.number !== current.number || local.name !== current.name) {
      this.chooseLocal.emit({ id: row.id, local });
    }
  }

  /** The chosen chapter when the list does not hold it (not loaded yet), so the choice still shows. */
  protected missing(row: AssignmentRow) {
    return !!row.chosen && !(row.chapters ?? []).some((chapter) => chapter.id === row.chosen?.id);
  }
}
