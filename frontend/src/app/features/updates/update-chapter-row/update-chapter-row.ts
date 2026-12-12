import { Component, DestroyRef, computed, inject, input, output, signal } from '@angular/core';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import type { MenuItem } from '@openng/optimus-ui/api';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { Chapter, Details } from '../../../core/api/catalog.models.js';
import type { ChapterUpdate } from '../../../core/api/chapter-updates.models.js';
import { DownloadsApi } from '../../../core/api/downloads-api.js';
import { LibraryApi } from '../../../core/api/library-api.js';
import { ReadingProgressApi } from '../../../core/api/reading-progress-api.js';
import type { ChapterProgress } from '../../../core/api/reading-progress.models.js';
import { StorageApi } from '../../../core/api/storage-api.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { Language } from '../../../core/localization/language.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { confirmChapterCancellation, confirmChapterRemoval } from '../../../shared/ui/chapter-actions/chapter-action-confirmation.js';
import { ChapterActions } from '../../../shared/ui/chapter-actions/chapter-actions.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';

@Component({
  imports: [ChapterActions, TranslatePipe],
  selector: 'app-update-chapter-row',
  styleUrl: './update-chapter-row.scss',
  templateUrl: './update-chapter-row.html',
})
export class UpdateChapterRow {
  readonly item = input.required<ChapterUpdate>();
  readonly changed = output<void>();
  private readonly auth = inject(AuthSession);
  private readonly runtime = inject(RuntimeStatus);
  private readonly availability = inject(SourceAvailability);
  private readonly progressApi = inject(ReadingProgressApi);
  private readonly downloadsApi = inject(DownloadsApi);
  private readonly storageApi = inject(StorageApi);
  private readonly libraryApi = inject(LibraryApi);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly language = inject(Language);
  private readonly translations = inject(TranslateService);
  private readonly actionPending = signal(false);
  private readonly errorState = signal('');
  private readonly menuData = signal<{ chapterId: string; details: Details; progress: ChapterProgress[] } | null>(null);
  private menuRequest?: AbortController;

  protected readonly pending = this.actionPending.asReadonly();
  protected readonly error = this.errorState.asReadonly();
  protected readonly read = computed(() => this.item().statuses.includes('completed'));
  protected readonly canDelete = computed(() => this.auth.hasRole('admin'));
  private readonly online = computed(() => this.item().availableAtSource && this.availability.sourceReady(this.item().sourceId));
  protected readonly canDownload = computed(
    () => this.auth.hasRole('curator') && this.online() && !this.availability.sourceBlocked(this.item().sourceId),
  );
  protected readonly activeJob = computed(() => {
    const item = this.item();

    return this.runtime.snapshot().jobs.find((job) => job.libraryId === item.libraryId && job.chapterId === item.chapterId);
  });
  protected readonly percent = computed(() => {
    const job = this.activeJob();

    if (!job) return null;
    if (job.status === 'PROCESSING') return 100;

    return job.sourcePageCount > 0 ? Math.min(100, Math.round((job.completedPages / job.sourcePageCount) * 100)) : null;
  });

  protected readonly menuItems = computed<MenuItem[]>(() => {
    this.language.effective();
    const item = this.item();
    const loaded = this.menuData();
    const data = loaded?.chapterId === item.chapterId ? loaded : null;
    const chapter = data && this.findChapter(data.details, item.chapterId);
    const translate = (key: string, params?: Record<string, string>) => String(this.translations.instant(key, params));
    const states = new Map(data?.progress.map((entry) => [entry.chapterId, entry.state]));
    const canMarkPrevious =
      !!chapter && !!data?.details.chapters.some((entry) => entry.readingOrder < chapter.readingOrder && states.get(entry.id) !== 'read');
    const canClear = item.statuses.includes('completed') || item.statuses.includes('started');
    const menu: MenuItem[] = [
      {
        label: translate(item.availableAtSource ? 'catalog.openExternal' : 'catalog.openExternalUnavailable'),
        disabled: !item.availableAtSource || !chapter || !chapter.url,
        ...(chapter && chapter.url ? { url: chapter.url, target: '_blank' } : {}),
      },
      {
        label: translate('progress.markPrevious'),
        disabled: this.pending() || !canMarkPrevious,
        command: () => void this.act(() => this.progressApi.markPrevious(item)),
      },
      { label: translate('progress.clear'), disabled: this.pending() || !canClear, command: () => void this.mark(false) },
    ];

    if (this.auth.hasRole('curator') && chapter) {
      const latest = chapter.latestVersionId ?? chapter.id;

      if (chapter.downloadedPreviousVersion || (chapter.downloaded && latest !== chapter.id)) {
        menu.push({
          label: translate('catalog.downloadCurrentVersion'),
          disabled: !this.canDownload() || this.pending(),
          command: () => void this.download(latest),
        });
      }

      for (const variant of chapter.variants ?? []) {
        if (variant.id === latest) continue;
        menu.push({
          label: translate('catalog.downloadEarlierVersion', { name: variant.name }),
          disabled: !this.canDownload() || this.pending() || variant.availableAtSource === false || variant.downloaded,
          command: () => void this.download(variant.id),
        });
      }
    }

    return menu;
  });

  constructor() {
    this.destroyRef.onDestroy(() => this.menuRequest?.abort());
  }

  protected async loadMenu() {
    this.menuRequest?.abort();
    const request = new AbortController();
    const item = this.item();

    this.menuRequest = request;
    this.menuData.set(null);
    this.errorState.set('');

    try {
      const [details, progress] = await Promise.all([
        this.libraryApi.resolve(item.sourceId, item.libraryId, request.signal),
        this.progressApi.work(item.sourceId, item.mangaId, request.signal),
      ]);

      if (!request.signal.aborted && this.item().chapterId === item.chapterId) {
        this.menuData.set({ chapterId: item.chapterId, details, progress: progress.chapters });
      }
    } catch (error) {
      if (!request.signal.aborted) this.errorState.set(errorMessage(error));
    }
  }

  protected mark(read: boolean) {
    const item = this.item();

    return this.act(() => this.progressApi.mark(item, read));
  }

  protected download(id = this.item().chapterId) {
    const item = this.item();

    if (item.bindingRevision === null || !this.canDownload()) return;

    return this.act(() => this.downloadsApi.submit(item.sourceId, item.mangaId, [id], item.libraryId, item.bindingRevision));
  }

  protected remove() {
    const item = this.item();

    if (!this.canDelete()) return;

    return this.act(async () => {
      if (!(await confirmChapterRemoval(this.confirmation, this.destroyRef, item.chapterName)) || !this.current(item)) return;
      const downloads = await this.downloadsApi.downloadedChapters(item.sourceId, item.mangaId);
      const download = downloads.find((entry) => entry.chapterKey === item.chapterKey || entry.listedChapterId === item.chapterId);

      if (download && this.current(item)) await this.storageApi.deleteChapter(download.downloadId);
    });
  }

  protected cancel() {
    const job = this.activeJob();
    const item = this.item();

    if (!job || !this.auth.hasRole('curator')) return;

    return this.act(async () => {
      if ((await confirmChapterCancellation(this.confirmation, this.destroyRef, item.chapterName)) && this.current(item)) {
        await this.downloadsApi.action(job.id, 'cancel');
        await this.runtime.refresh();
      }
    });
  }

  private findChapter(details: Details, id: string): Chapter | undefined {
    return details.chapters.find((chapter) => chapter.id === id || chapter.variants?.some((variant) => variant.id === id));
  }

  private current(item: ChapterUpdate) {
    const current = this.item();

    return !this.destroyRef.destroyed && current.libraryId === item.libraryId && current.chapterId === item.chapterId;
  }

  private async act(run: () => Promise<unknown>) {
    if (this.pending()) return;
    const item = this.item();

    this.actionPending.set(true);
    this.errorState.set('');

    try {
      await run();

      if (this.current(item)) this.changed.emit();
    } catch (error) {
      if (this.current(item)) this.errorState.set(errorMessage(error));
    } finally {
      if (!this.destroyRef.destroyed) this.actionPending.set(false);
    }
  }
}
