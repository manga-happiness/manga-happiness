import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { sourceStatusLookup } from '../../../core/api/chapter-status.models.js';
import {
  LucideArrowLeft,
  LucideCheck,
  LucideLoaderCircle,
  LucideRotateCcw,
  LucideSearch,
  LucideTriangleAlert,
  LucideUpload,
} from '@lucide/angular';
import { NgTemplateOutlet } from '@angular/common';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { errorMessage } from '../../../core/api/api-errors.js';
import { CatalogApi } from '../../../core/api/catalog-api.js';
import type { Manga, Source } from '../../../core/api/catalog.models.js';
import {
  ACCOUNT_GROUP_IDS,
  BACKUP_GROUP_IDS,
  reviewsDownloads,
  pendingItemMessage,
  stepsOf,
  visibleStep,
  type RestoreOutput,
  type WizardStep,
  type RestoreWork,
} from '../../../core/api/restore.models.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import {
  ChapterAssignmentTable,
  type AssignmentNote,
  type AssignmentRow,
  type AssignmentTexts,
} from '../../../shared/ui/chapter-assignment-table/chapter-assignment-table.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { RESTORED_PARAMETER, RestoreWizard } from '../data-access/restore-wizard.js';

/** Outputs the downloads step still lets the administrator change; a download of a work the restore removes is always deleted. */
export function assignable(output: RestoreOutput): boolean {
  return output.reason !== 'WORK_REMOVED' && (output.state === 'PENDING' || output.state === 'ASSIGNED' || output.state === 'DELETE');
}

/** Translation keys of the downloads table, the same table the chapter import review uses. */
export const RESTORE_TABLE_TEXTS: AssignmentTexts = {
  caption: 'restore.downloads.caption',
  selectVisible: 'restore.downloads.selectVisible',
  selectItem: 'restore.downloads.selectNamed',
  markItem: 'restore.downloads.selectNamed',
  chapterFor: 'restore.downloads.chapterFor',
  acceptFor: 'restore.downloads.acceptFor',
  accept: 'restore.downloads.accept',
  chooseChapter: 'restore.downloads.chooseChapter',
  previousVersion: 'restore.downloads.previousVersion',
  empty: 'restore.downloads.empty',
  columns: {
    mark: 'restore.downloads.select',
    item: 'restore.downloads.output',
    status: 'restore.downloads.status',
    work: 'restore.downloads.work',
    chapter: 'restore.downloads.chapter',
  },
};

/** An output found in the download folder as a row of the shared assignment table. */
function restoreWorkStatus(work: RestoreWork, chapterId?: string) {
  return sourceStatusLookup(work.targetSourceId ?? work.sourceId, work.targetMangaId ?? work.mangaId, chapterId);
}

export function outputRow(output: RestoreOutput, works: readonly RestoreWork[]): AssignmentRow {
  const work = works.find((candidate) => candidate.libraryId === output.libraryId);
  const suggested = works.find((candidate) => candidate.libraryId === output.suggestedLibraryId);
  const suggestedChapter = suggested?.chapters.find((chapter) => chapter.chapterId === output.suggestedChapterId);
  const kept = output.state === 'LINKED' || output.state === 'ADOPTED';
  const statusNotes: AssignmentNote[] =
    output.reason && (output.state === 'PENDING' || output.reason === 'WORK_REMOVED')
      ? [{ key: `restore.downloads.reasons.${output.reason}` }]
      : [];
  const keptChapter = kept ? work?.chapters.find((chapter) => chapter.chapterId === output.targetChapterId) : undefined;
  const chosen = work?.chapters.find((chapter) => chapter.chapterId === output.targetChapterId);

  return {
    id: output.jobId,
    name: output.name,
    status: {
      key: `restore.downloads.states.${output.state}`,
      tone: kept || output.state === 'ASSIGNED' ? 'complete' : 'failed',
    },
    statusNotes,
    marked: null,
    markDisabled: true,
    selectable: assignable(output),
    work: work && output.state !== 'PENDING' && output.state !== 'DELETE' ? { title: work.targetTitle ?? work.title, notes: [] } : null,
    suggestion:
      output.state === 'PENDING' && suggested && suggestedChapter
        ? {
            label: {
              key: 'restore.downloads.suggestedWork',
              params: { title: suggested.targetTitle ?? suggested.title, chapter: suggestedChapter.name },
            },
            title: suggested.targetTitle ?? suggested.title,
            notes: [{ key: 'restore.downloads.suggested' }],
            acceptable: true,
          }
        : null,
    noWork: { key: 'restore.downloads.noTarget' },
    chapters:
      output.state === 'ASSIGNED' && work
        ? work.chapters.map((chapter) => ({
            id: chapter.chapterId,
            name: chapter.name,
            lookup: restoreWorkStatus(work, chapter.chapterId),
          }))
        : null,
    chapterId: output.state === 'ASSIGNED' ? output.targetChapterId : null,
    chosen: output.state === 'ASSIGNED' && chosen ? { id: chosen.chapterId, name: chosen.name } : null,
    chapterNotes: keptChapter ? [{ key: 'restore.downloads.chapterName', params: { name: keptChapter.name }, tone: 'plain' }] : [],
    conflict: false,
    invalid: output.state === 'DELETE',
  };
}

/**
 * The restore wizard (administrators): file and password (with the file's metadata before the
 * password), analysis, sources, works, downloads, confirmation and report; the sources, works and
 * downloads steps appear only when the file has their groups. The session lives on the server, so
 * the page resumes at its step after the browser closes. Nothing is replaced before the
 * confirmation, which lists the groups replaced and kept, what goes with the rows it replaces and
 * the sessions that end, offers keeping the restorer's own account and the current secrets, and
 * uses the shared dialog.
 */
@Component({
  selector: 'app-restore-page',
  imports: [
    ChapterStatusFilter,
    LucideArrowLeft,
    LucideCheck,
    LucideLoaderCircle,
    LucideRotateCcw,
    LucideSearch,
    LucideTriangleAlert,
    LucideUpload,
    FormsModule,
    NgTemplateOutlet,
    TranslatePipe,
    ButtonModule,
    PasswordField,
    UiDate,
    UiNumber,
    ChapterAssignmentTable,
  ],
  providers: [RestoreWizard],
  templateUrl: './restore-page.html',
  styleUrl: './restore-page.scss',
})
export class RestorePage {
  protected readonly wizard = inject(RestoreWizard);
  private readonly catalog = inject(CatalogApi);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly router = inject(Router);
  /** True on the page the wizard loaded again after the server came back with the restored database. */
  private readonly route = inject(ActivatedRoute);
  private readonly reloaded = signal(this.route.snapshot.queryParamMap.has(RESTORED_PARAMETER));
  protected readonly restoredNotice = computed(() => this.wizard.restarted() || this.reloaded());

  protected readonly session = this.wizard.session;
  protected readonly steps = computed(() => stepsOf(this.session()));
  protected readonly pendingMessage = pendingItemMessage;
  /** The groups of the file, which the restore replaces, and the ones that stay as they are. */
  protected readonly groups = computed(() => this.session()?.header?.groups ?? []);
  protected readonly keptGroups = computed(() => BACKUP_GROUP_IDS.filter((group) => !this.groups().includes(group)));
  /** The account groups of the file whose rows of the restorer's own account can stay. */
  protected readonly accountGroups = computed(() => ACCOUNT_GROUP_IDS.filter((group) => this.groups().includes(group)));
  protected readonly options = computed(() => this.session()?.options);
  /** True when the file has accounts but not the restorer's. */
  protected readonly ownAccountMissing = computed(() => {
    const account = this.session()?.account;

    return !!account && !account.inFile;
  });
  protected readonly removed = computed(() => Object.entries(this.session()?.impact?.removed ?? {}).filter(([, count]) => count > 0));
  protected readonly downloadsReviewed = computed(() => reviewsDownloads(this.session()));
  protected readonly overview = this.wizard.overview;
  protected readonly step = computed<WizardStep>(() => visibleStep(this.session()));
  protected readonly keepDownloads = signal(true);
  protected readonly password = signal('');
  protected readonly file = signal<File | null>(null);

  /** Sources the administrator unchecked; every other referenced source starts checked. */
  private readonly uncheckedState = signal<ReadonlySet<string>>(new Set());
  /** Sources confirmed for reinstallation. */
  protected readonly confirmed = computed<ReadonlySet<string>>(
    () =>
      new Set(
        (this.session()?.sources ?? [])
          .filter((source) => source.repositoryUrl && source.state !== 'INSTALLED' && source.state !== 'INSTALLING')
          .map((source) => source.sourceId)
          .filter((id) => !this.uncheckedState().has(id)),
      ),
  );

  /** The work whose source is being changed, the installed sources and the search for it. */
  protected readonly replacing = signal<string | null>(null);
  protected readonly installed = signal<Source[]>([]);
  protected readonly searchSource = signal('');
  protected readonly searchText = signal('');
  protected readonly results = signal<Manga[]>([]);
  protected readonly searching = signal(false);
  protected readonly searchError = signal('');

  private readonly selectedOutputsState = signal<ReadonlySet<string>>(new Set());
  protected readonly selectedOutputs = this.selectedOutputsState.asReadonly();
  protected readonly batchWork = signal('');
  protected readonly batchChapter = signal('');

  protected readonly works = computed(() => this.session()?.works ?? []);
  protected readonly selectedWorks = computed(() => this.works().filter((work) => work.selected));
  protected readonly outputs = computed(() => this.session()?.outputs ?? []);
  protected readonly installedIds = computed(
    () => new Set((this.session()?.sources ?? []).filter((source) => source.state === 'INSTALLED').map((source) => source.sourceId)),
  );
  protected readonly batchChapters = computed(() => this.works().find((work) => work.libraryId === this.batchWork())?.chapters ?? []);
  protected readonly counts = computed(() => Object.entries(this.session()?.counts ?? {}).filter(([, count]) => count > 0));
  protected readonly tableTexts = RESTORE_TABLE_TEXTS;
  private readonly statusResults = inject(ChapterStatusResults);
  protected readonly workStatuses = this.statusResults.list(this.works, restoreWorkStatus);
  protected readonly searchStatuses = this.statusResults.list(this.results, (manga) => sourceStatusLookup(manga.sourceId, manga.id));
  protected readonly batchWorkStatuses = this.statusResults.list(this.selectedWorks, restoreWorkStatus);
  protected readonly batchChapterStatuses = this.statusResults.list(this.batchChapters, (chapter) => {
    const work = this.works().find((item) => item.libraryId === this.batchWork());

    return work ? restoreWorkStatus(work, chapter.chapterId) : null;
  });
  protected readonly outputStatuses = this.statusResults.list(this.outputs, (output) => {
    const work = this.works().find((item) => item.libraryId === output.libraryId);

    if (work && output.targetChapterId) return restoreWorkStatus(work, output.targetChapterId);

    return output.chapterId ? sourceStatusLookup(output.sourceId, output.mangaId, output.chapterId) : null;
  });
  protected readonly skippedStatuses = this.statusResults.list(
    computed(() => this.overview()?.report?.worksSkipped ?? []),
    () => null,
  );
  protected readonly unmatchedStatuses = this.statusResults.list(
    computed(() => this.overview()?.report?.unmatchedProgress ?? []),
    () => null,
  );
  protected readonly rows = computed(() => this.outputStatuses.matches().map((output) => outputRow(output, this.works())));

  constructor() {
    void this.wizard.load();
  }

  protected startAnother() {
    if (this.reloaded()) {
      this.reloaded.set(false);
      void this.router.navigate([], { relativeTo: this.route, queryParams: {}, replaceUrl: true });
    }

    return this.wizard.startAnother();
  }

  protected stepIndex(step: WizardStep) {
    return this.steps().indexOf(step === 'APPLYING' ? 'CONFIRM' : step);
  }

  protected back() {
    void this.router.navigate(['/settings'], { queryParams: { page: 'backup' }, fragment: 'restore' });
  }

  protected reportRemoved(removed: Record<string, number>) {
    return Object.entries(removed).filter(([, count]) => count > 0);
  }

  protected has(group: string) {
    return this.groups().includes(group);
  }

  /** Keeps or not the rows of [group] of the restorer's own account. */
  protected keepAccountGroup(group: string, checked: boolean) {
    const current = this.options()?.keptAccountGroups ?? [];

    void this.wizard.options({
      keptAccountGroups: checked ? [...new Set([...current, group])] : current.filter((value) => value !== group),
    });
  }

  protected chooseFile(event: Event) {
    this.file.set((event.target as HTMLInputElement).files?.[0] ?? null);
  }

  /** Sending the file is what starts the restore: the session begins with "Manter downloads" and receives the file. */
  protected async upload() {
    const file = this.file();

    if (file) {
      await this.wizard.begin(this.keepDownloads(), file);
    }
  }

  protected async open() {
    if (await this.wizard.open(this.password() || null)) {
      this.password.set('');
    }
  }

  protected toggleSource(sourceId: string, checked: boolean) {
    this.uncheckedState.update((current) => {
      const next = new Set(current);

      if (checked) {
        next.delete(sourceId);
      } else {
        next.add(sourceId);
      }

      return next;
    });
  }

  protected install() {
    void this.wizard.install([...this.confirmed()]);
  }

  protected async replace(work: RestoreWork) {
    this.replacing.set(work.libraryId);
    this.results.set([]);
    this.searchText.set(work.title);
    this.searchError.set('');

    try {
      const sources = await this.catalog.sources();

      this.installed.set(sources.filter((source) => this.installedIds().has(source.id)));
      this.searchSource.set(this.installed()[0]?.id ?? '');
    } catch (error) {
      this.searchError.set(errorMessage(error));
    }
  }

  protected async search() {
    const source = this.searchSource();
    const text = this.searchText().trim();

    if (!source || !text) {
      return;
    }

    this.searching.set(true);
    this.searchError.set('');

    try {
      this.results.set((await this.catalog.search(source, text, 1, {})).items);
    } catch (error) {
      this.searchError.set(errorMessage(error));
    } finally {
      this.searching.set(false);
    }
  }

  protected async choose(manga: Manga) {
    const libraryId = this.replacing();

    if (libraryId && (await this.wizard.replaceSource(libraryId, manga.sourceId, manga.id))) {
      this.replacing.set(null);
      this.results.set([]);
    }
  }

  protected toggleOutput(id: string, checked: boolean) {
    this.selectedOutputsState.update((current) => {
      const next = new Set(current);

      if (checked) {
        next.add(id);
      } else {
        next.delete(id);
      }

      return next;
    });
  }

  protected toggleOutputs(checked: boolean) {
    this.selectedOutputsState.update((current) => {
      const next = new Set(current);

      for (const output of this.outputStatuses.matches().filter(assignable)) {
        if (checked) next.add(output.jobId);
        else next.delete(output.jobId);
      }

      return next;
    });
  }

  /** Accepts the suggestion of one output by canonical number. */
  protected acceptOutput(id: string) {
    const output = this.outputs().find((candidate) => candidate.jobId === id);

    if (output?.suggestedLibraryId && output.suggestedChapterId) {
      void this.wizard.assign([id], output.suggestedLibraryId, output.suggestedChapterId);
    }
  }

  /** Changes the chapter of an output assigned by hand. */
  protected chooseOutputChapter(id: string, chapterId: string) {
    const output = this.outputs().find((candidate) => candidate.jobId === id);

    if (output?.libraryId) {
      void this.wizard.assign([id], output.libraryId, chapterId);
    }
  }

  protected outputOf(id: string) {
    return this.outputs().find((output) => output.jobId === id);
  }

  protected async assignSelected(remove = false) {
    const ids = [...this.selectedOutputs()];

    if (!ids.length) {
      return;
    }

    const libraryId = remove ? null : this.batchWork() || null;
    const chapterId = remove ? null : this.batchChapter() || null;

    if (await this.wizard.assign(ids, libraryId, chapterId, remove)) {
      this.selectedOutputsState.set(new Set());
    }
  }

  protected async apply() {
    const session = this.session();

    if (!session || session.impact?.administrator === false) {
      return;
    }

    const accepted = await this.confirmation.ask(
      {
        header: 'restore.confirm.title',
        message: 'restore.confirm.message',
        params: {
          works: this.selectedWorks().length,
          skipped: this.works().length - this.selectedWorks().length,
          deletions: session.deletions ?? 0,
          sessions: session.impact?.sessionsEnding ?? 0,
        },
        accept: 'restore.confirm.accept',
        reject: 'restore.cancelAction',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.wizard.apply();
    }
  }

  protected async cancel() {
    const accepted = await this.confirmation.ask(
      {
        header: 'restore.cancel.title',
        message: 'restore.cancel.message',
        accept: 'restore.cancel.accept',
        reject: 'restore.cancel.keep',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.wizard.cancel();
    }
  }

  protected async undo() {
    const accepted = await this.confirmation.ask(
      {
        header: 'restore.undo.title',
        message: 'restore.undo.message',
        accept: 'restore.undo.accept',
        reject: 'restore.cancelAction',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.wizard.undo();
    }
  }
}
