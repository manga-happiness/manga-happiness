import {
  LucideArrowLeft,
  LucideArrowRight,
  LucideBookCheck,
  LucideCheck,
  LucideCloudOff,
  LucideDownload,
  LucideExternalLink,
  LucideHistory,
  LucideImageUp,
  LucideLink,
  LucideLoaderCircle,
  LucidePlay,
} from '@lucide/angular';
import { DOCUMENT, NgTemplateOutlet } from '@angular/common';
import { Component, DestroyRef, ElementRef, computed, effect, inject, input, output, signal, untracked, viewChild } from '@angular/core';
import { RouterLink, type Params } from '@angular/router';
import { TranslatePipe, TranslateService, translate } from '@ngx-translate/core';
import type { MenuItem } from '@openng/optimus-ui/api';
import { Paginator } from '@openng/optimus-ui/paginator';
import { TieredMenu } from '@openng/optimus-ui/tieredmenu';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import type { PaginatorState } from '@openng/optimus-ui/types/paginator';
import { errorCodeMessage } from '../../../core/api/api-errors.js';
import type { Chapter, Details, RefreshPart, ReplacedChapter } from '../../../core/api/catalog.models.js';
import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { Language } from '../../../core/localization/language.js';
import { readableChapterRoute, readerRoute } from '../../../core/reader/reader-route.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { CatalogSkeleton } from '../../../shared/ui/catalog-skeleton/catalog-skeleton.js';
import { confirmChapterCancellation, confirmChapterRemoval } from '../../../shared/ui/chapter-actions/chapter-action-confirmation.js';
import { ChapterActions } from '../../../shared/ui/chapter-actions/chapter-actions.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { LocalChapterBadge } from '../../../shared/ui/local-chapter-badge/local-chapter-badge.js';
import { MangaCover } from '../../../shared/ui/manga-cover/manga-cover.js';
import { RefreshButton } from '../../../shared/ui/refresh-button/refresh-button.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ChapterDownloads } from '../data-access/chapter-downloads.js';
import type { ChapterDownloadState } from '../data-access/chapter-downloads.js';
import { ReadingProgressState } from '../data-access/reading-progress-state.js';
import { TrackerLinksState } from '../data-access/tracker-links-state.js';
import { TrackerLinkDialog } from '../tracker-link-dialog/tracker-link-dialog.js';
import { chapterRowState, earlierVersions, latestVersionId, latestVersionName } from './chapter-files.js';
import { chapterMatchesStatus } from './chapter-matches-status.js';
import { chapterThumbnail } from './chapter-thumbnail.js';
import { chaptersInReadingOrder } from './chapter-order.js';

/** The first option is the default page size. */
const CHAPTERS_PER_PAGE_OPTIONS = [10, 20, 50, 100];

/** How many alternative names show before the person asks for all of them. */
const OTHER_NAMES_SHOWN = 3;

const identity = (details: Details) => details.manga.libraryId ?? `${details.manga.sourceId}\u0000${details.manga.id}`;

/**
 * Details and chapter actions shared by search and library. It presents data and emits
 * intents; the owning page coordinates library, refresh and download requests. The download
 * state of each chapter follows the application SSE snapshot, and deleting one chapter's files
 * is handled here. The signed-in user's own reading progress, the next reading action and the
 * read marks are offered to every role, independently of curation.
 */
/** The outcome of a SHA-256 check shown on the screen: a translation key and its parameters. */
interface VerificationNotice {
  readonly tone: 'success' | 'error';
  readonly key: string;
  readonly params: Readonly<Record<string, unknown>>;
}

@Component({
  selector: 'app-manga-details',
  imports: [
    LucideArrowLeft,
    LucideArrowRight,
    LucideBookCheck,
    LucideCheck,
    LucideCloudOff,
    LucideDownload,
    LucidePlay,
    LucideExternalLink,
    LucideHistory,
    LucideImageUp,
    LucideLink,
    LucideLoaderCircle,
    TranslatePipe,
    TrackerLinkDialog,
    RouterLink,
    NgTemplateOutlet,
    Paginator,
    TieredMenu,
    TooltipModule,
    UiDate,
    UiNumber,
    MangaCover,
    RefreshButton,
    CatalogSkeleton,
    ChapterStatusFilter,
    ChapterActions,
    LocalChapterBadge,
  ],
  providers: [ChapterDownloads, ReadingProgressState, TrackerLinksState],
  templateUrl: './manga-details.html',
  styleUrl: './manga-details.scss',
})
export class MangaDetails {
  protected readonly availability = inject(SourceAvailability);
  private readonly auth = inject(AuthSession);
  readonly data = input.required<Details>();
  readonly loading = input(false);
  readonly refreshing = input<RefreshPart | null>(null);
  readonly removable = input(false);
  /** False when the owning page renders back/add/remove in its own toolbar. */
  readonly showActions = input(true);
  readonly sourceEnabled = input(true);
  readonly backLabel = input('search.text11');
  /** Query parameters carried to the reader links (the work page origin); none by default. */
  readonly readerParams = input<Params>({});
  readonly submitting = input(false);
  readonly sent = input<number | null>(null);
  readonly downloadError = input('');
  /** Only the library page offers refreshing the stored cover, and only for bound entries. */
  readonly coverRefresh = input(false);
  readonly coverRefreshing = input(false);
  /** Only the library page lets curators choose a cover, also for a work without a source. */
  readonly coverUpload = input(false);
  /** False for readers: stored details only, without refresh or downloads. */
  readonly editable = input(true);
  /** The library page synchronizes linked trackers that ask for it when the work opens. */
  readonly syncOnOpen = input(false);
  readonly back = output<void>();
  readonly add = output<void>();
  readonly remove = output<void>();
  readonly refresh = output<RefreshPart>();
  readonly download = output<string[]>();
  readonly refreshCover = output<void>();
  readonly uploadCover = output<void>();
  /** The stored chapter list changed here (a local chapter left with its files); no source is queried. */
  readonly chaptersChanged = output<void>();

  protected readonly busy = computed(() => this.submitting() || this.loading());
  protected readonly updatingDetails = computed(() => this.refreshing() === 'DETAILS' || this.refreshing() === 'ALL');
  protected readonly updatingChapters = computed(() => this.refreshing() === 'CHAPTERS' || this.refreshing() === 'ALL');
  /** The other names of the work; a long list starts with the first ones. */
  protected readonly otherNames = computed(() => this.data().alternativeTitles ?? []);
  protected readonly otherNamesExpanded = signal(false);
  protected readonly shownNames = computed(() =>
    this.otherNamesExpanded() ? this.otherNames() : this.otherNames().slice(0, OTHER_NAMES_SHOWN),
  );
  protected readonly hiddenNames = computed(() => Math.max(this.otherNames().length - OTHER_NAMES_SHOWN, 0));
  protected readonly synopsisExpanded = signal(false);
  protected readonly synopsisPreview = computed(() => {
    const description = this.data().manga.description;

    if (!description || description.length <= 180) {
      return description;
    }

    const prefix = description.slice(0, 177);
    const boundary = prefix.search(/\s+\S*$/u);

    return `${(boundary > 0 ? prefix.slice(0, boundary) : prefix).trimEnd()}…`;
  });
  protected readonly sourceAvailable = computed(() => this.sourceEnabled() && this.availability.sourceReady(this.data().manga.sourceId));
  protected readonly admissionAllowed = computed(
    () => this.sourceAvailable() && !this.availability.sourceBlocked(this.data().manga.sourceId),
  );
  protected readonly language = inject(Language);
  /** Removing downloaded files is storage management, which only administrators may do. */
  protected readonly canDeleteDownloads = computed(() => this.auth.hasRole('admin'));
  /** Curators and administrators cancel an unfinished download from the same chapter control. */
  protected readonly canCancelDownloads = computed(() => this.auth.hasRole('curator'));
  /** Checking a downloaded chapter's files against their SHA-256 reads them all, so it is for curators and administrators. */
  protected readonly canVerifyDownloads = computed(() => this.auth.hasRole('curator'));
  private readonly verificationState = signal<VerificationNotice | null>(null);
  /** The outcome of the last SHA-256 check, as a translation key and its parameters. */
  protected readonly verification = this.verificationState.asReadonly();
  protected readonly downloads = inject(ChapterDownloads);
  protected readonly progress = inject(ReadingProgressState);
  protected readonly trackers = inject(TrackerLinksState);
  /** Failed synchronizations the link's own last-exchange notice does not already show. */
  protected readonly unreportedSyncFailures = computed(() =>
    this.trackers.syncFailures().filter((failure) => !this.trackers.linkOf(failure.connectionId)?.lastError),
  );
  protected readonly linking = signal(false);
  private readonly trackersButton = viewChild<ElementRef<HTMLButtonElement>>('trackersButton');
  /** Reader route of the next reading action; the reader resumes a partial chapter by itself. */
  protected readonly nextRoute = computed(() => {
    const chapter = this.progress.next()?.chapter;

    return chapter ? readerRoute(chapter) : null;
  });
  /** Translation of the next reading action: by chapter number when it has one, else by name. */
  protected readonly nextLabel = computed(() => {
    const next = this.progress.next();
    const chapter = next?.chapter;

    if (!chapter || (next.kind !== 'start' && next.kind !== 'continue')) {
      return null;
    }

    return chapter.number
      ? { key: `progress.${next.kind}`, params: { number: chapter.number } }
      : { key: `progress.${next.kind}Named`, params: { name: chapter.name } };
  });
  /** Download state per chapter id; chapters without an entry can be downloaded. */
  protected readonly downloadStates = computed(() => this.downloads.states(this.data().manga.sourceId, this.data().manga.id));
  protected readonly latestVersionName = latestVersionName;
  /** The state each chapter row shows, files of a previous version of the chapter included. */
  protected readonly rowStates = computed(() => {
    const states = this.downloadStates();

    return new Map(this.data().chapters.map((chapter) => [chapter.id, chapterRowState(chapter, states)]));
  });
  protected readonly nextDownload = computed(() => {
    const chapter = this.progress.next()?.chapter;

    if (!chapter) {
      return null;
    }

    const state = this.downloadStates().get(chapter.chapterId);

    return state?.kind === 'active' ? { name: chapter.name, percent: state.percent } : null;
  });
  private readonly progressReady = computed(
    () => !!this.progress.next() && !this.progress.loading() && !this.progress.error() && !this.progress.markingPrevious(),
  );
  protected readonly canDownload = computed(() => this.editable() && this.admissionAllowed() && !this.busy() && !this.updatingChapters());
  private readonly orderedChapters = computed(() => chaptersInReadingOrder(this.data().chapters));
  private readonly chapterPositions = computed(() => new Map(this.orderedChapters().map((chapter, index) => [chapter.id, index])));
  private readonly unreadInReadingOrder = computed(() => {
    const progress = this.progress.chapters();

    return this.orderedChapters().filter((chapter) => progress.get(chapter.id)?.state !== 'read');
  });
  private readonly availableChapters = computed(() => this.orderedChapters().filter((chapter) => chapter.availableAtSource !== false));
  private readonly availableDownloads = computed(() => {
    const rows = this.rowStates();

    return this.availableChapters().filter((chapter) => !rows.get(chapter.id)?.state);
  });
  private readonly unreadDownloads = computed(() => {
    const progress = this.progress.chapters();

    return this.availableDownloads().filter((chapter) => progress.get(chapter.id)?.state !== 'read');
  });
  private readonly nextDownloads = computed(() => {
    const id = this.progress.next()?.chapter?.chapterId;
    const eligible = this.unreadDownloads();
    const positions = this.chapterPositions();
    const start = id ? positions.get(id) : undefined;

    if (start === undefined) {
      return eligible;
    }

    const first = eligible.findIndex((chapter) => positions.get(chapter.id)! >= start);

    return first === -1 ? eligible : eligible.slice(first);
  });
  private readonly downloadOptions = [
    { label: translate('catalog.downloadNext'), count: 1 },
    { label: translate('catalog.downloadNextCount', { count: 5 }), count: 5 },
    { label: translate('catalog.downloadNextCount', { count: 10 }), count: 10 },
    { label: translate('catalog.downloadNextCount', { count: 25 }), count: 25 },
    { label: translate('catalog.downloadUnread'), count: null },
    { label: translate('catalog.downloadAll'), count: 'all' },
  ] as const;
  protected readonly canDownloadBatch = computed(() => {
    if (!this.canDownload()) return false;
    const rows = this.rowStates();

    return this.availableChapters().some((chapter) => rows.get(chapter.id)?.state?.kind !== 'downloaded');
  });
  protected readonly downloadMenuItems = computed<MenuItem[]>(() =>
    this.downloadOptions.map(({ label, count }) => ({
      label: String(label()),
      disabled: !this.canDownload() || !this.downloadSelection(count).length,
      command: () => this.downloadBatch(count),
    })),
  );
  private readonly openExternalLabel = translate('catalog.openExternal');
  private readonly openExternalUnavailableLabel = translate('catalog.openExternalUnavailable');
  private readonly markPreviousLabel = translate('progress.markPrevious');
  private readonly clearProgressLabel = translate('progress.clear');
  private readonly downloadCurrentVersionLabel = translate('catalog.downloadCurrentVersion');
  private readonly verifyChapterLabel = translate('catalog.verifyChapter');
  private readonly translations = inject(TranslateService);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  /** Whether the chapter's installed source can read it online right now. */
  private readonly readableOnline = computed(() => this.sourceEnabled() && this.availability.sourceReady(this.data().manga.sourceId));
  protected readonly chaptersPerPageOptions = CHAPTERS_PER_PAGE_OPTIONS;
  private readonly chaptersPerPageState = signal(CHAPTERS_PER_PAGE_OPTIONS[0]!);
  protected readonly chaptersPerPage = this.chaptersPerPageState.asReadonly();
  private readonly page = signal(1);
  protected readonly selectedStatuses = signal<readonly ChapterStatus[]>([]);
  protected readonly needsProgress = computed(() => this.selectedStatuses().some((status) => status !== 'downloaded'));
  protected readonly waitingForStatus = computed(() => this.needsProgress() && this.progress.loading());
  protected readonly matchingChapters = computed(() => {
    const selected = this.selectedStatuses();
    const chapters = this.data().chapters;

    if (!selected.length) return chapters;
    const progress = this.progress.chapters();
    const copies = this.downloads.downloaded();

    return chapters.filter((chapter) => {
      const downloaded = copies.has(chapter.id) || (chapter.variants ?? []).some((variant) => copies.has(variant.id));

      return chapterMatchesStatus(selected, progress.get(chapter.id)?.state, downloaded);
    });
  });
  protected readonly pageCount = computed(() => Math.max(1, Math.ceil(this.matchingChapters().length / this.chaptersPerPage())));
  /** Pagination stays visible while a smaller page size would split the list. */
  protected readonly paginated = computed(() => this.matchingChapters().length > CHAPTERS_PER_PAGE_OPTIONS[0]!);
  /** The visible page, kept in range when a refresh shortens the chapter list. */
  protected readonly currentPage = computed(() => Math.min(this.page(), this.pageCount()));
  /** Thumbnail links that failed to load in this view; their rows show no image. */
  private readonly failedThumbnailLinks = signal<ReadonlySet<string>>(new Set());
  protected readonly failedThumbnails = this.failedThumbnailLinks.asReadonly();
  protected readonly chapterThumbnail = chapterThumbnail;
  protected readonly pageChapters = computed(() => {
    const size = this.chaptersPerPage();
    const start = (this.currentPage() - 1) * size;

    return this.matchingChapters().slice(start, start + size);
  });
  protected readonly chapterMenuItems = computed(() => {
    const firstUnread = this.unreadInReadingOrder()[0];
    const reading = this.progress.chapters();
    const positions = this.chapterPositions();
    const firstUnreadPosition = firstUnread ? positions.get(firstUnread.id)! : Infinity;
    const canMark = this.progressReady() && this.progress.marking().size === 0 && !this.updatingChapters();
    const rows = this.rowStates();
    const states = this.downloadStates();

    // Read so the labels below follow the language and its loaded translations.
    this.language.effective();
    this.downloadCurrentVersionLabel();
    const verifying = !!this.downloads.verifying();

    return new Map(
      this.pageChapters().map((chapter) => [
        chapter.id,
        [
          chapter.availableAtSource === false
            ? { label: String(this.openExternalUnavailableLabel()), disabled: true }
            : {
                label: String(this.openExternalLabel()),
                ...(chapter.url ? { url: chapter.url, target: '_blank' } : { disabled: true }),
              },
          {
            label: String(this.markPreviousLabel()),
            disabled: !canMark || firstUnreadPosition >= positions.get(chapter.id)!,
            command: () => void this.progress.markPrevious(this.chapterIdentity(chapter)),
          },
          {
            label: String(this.clearProgressLabel()),
            disabled: !canMark || !['reading', 'read'].includes(reading.get(chapter.id)?.state ?? 'unread'),
            command: () => this.markChapter(chapter, false),
          },
          // A curator may check the downloaded files against every SHA-256 of their manifest.
          ...this.verifyItems(chapter, states.get(chapter.id), verifying),
          // Files of a previous version are read meanwhile; a curator may download this version instead.
          ...(this.editable() && rows.get(chapter.id)?.previousVersion
            ? [
                {
                  label: String(this.downloadCurrentVersionLabel()),
                  disabled: !this.canDownload() || chapter.availableAtSource === false,
                  command: () => this.downloadLatest(chapter),
                },
              ]
            : []),
          // Each older variant of the chapter number the source still lists can be downloaded too.
          ...(this.editable()
            ? earlierVersions(chapter).map((variant) => ({
                // A number has one download: the version chosen here takes the place of the one on the disk.
                label: String(
                  this.translations.instant(
                    states.get(chapter.id)?.kind === 'downloaded'
                      ? 'catalog.downloadEarlierVersionReplacing'
                      : 'catalog.downloadEarlierVersion',
                    { name: variant.name },
                  ),
                ),
                disabled: !this.canDownload() || variant.availableAtSource === false || states.has(variant.id),
                command: () => this.downloadVersion(variant.id),
              }))
            : []),
        ] satisfies MenuItem[],
      ]),
    );
  });
  /** Narrow screens drop the first/last buttons and show fewer page links, so it fits one row. */
  protected readonly compactPaginator = signal(false);
  /** Scoped Optimus tokens for narrow screens: no side padding and slightly smaller buttons. */
  protected readonly compactPaginatorTokens = {
    root: { padding: '0.5rem 0' },
    navButton: { width: '2.25rem', height: '2.25rem' },
  };
  private shown = '';

  constructor() {
    const runtime = inject(RuntimeStatus);

    effect(() => {
      runtime.chapterStatusRevision();

      if (this.selectedStatuses().length) untracked(() => void this.progress.reload());
    });
    // Same width as `$mobile` in src/styles/_breakpoints.scss.
    const narrow = inject(DOCUMENT).defaultView?.matchMedia?.('(max-width: 760px)');

    if (narrow) {
      const update = () => this.compactPaginator.set(narrow.matches);

      update();
      narrow.addEventListener('change', update);
      inject(DestroyRef).onDestroy(() => narrow.removeEventListener('change', update));
    }

    effect(() => {
      const current = identity(this.data());

      if (current !== this.shown) {
        this.shown = current;
        this.page.set(1);
        this.selectedStatuses.set([]);
        this.synopsisExpanded.set(false);
        this.otherNamesExpanded.set(false);
      }
    });
    // Each new or refreshed list brings the downloaded state; the work's downloaded chapters follow it.
    effect(() => {
      const data = this.data();

      untracked(() => this.downloads.follow(data.manga.sourceId, data.manga.id, data.chapters));
    });
    // Every new or refreshed list loads the user's progress; another work never inherits it.
    effect(() => {
      const work = progressWork(this.data());

      untracked(() => {
        void this.progress.load(work);
        void this.trackers.load(work);
      });
    });
    // Linking or a counter saved by hand may change the read marks on the server.
    effect(() => {
      if (this.trackers.localChanges() > 0) {
        untracked(() => void this.progress.reload());
      }
    });
    // Opening a linked library work synchronizes once per visit; imported read marks reload the progress.
    effect(() => {
      const work = progressWork(this.data());

      if (this.syncOnOpen()) {
        untracked(
          () =>
            void this.trackers.synchronize(work).then((imported) => {
              if (imported) {
                void this.progress.reload();
              }
            }),
        );
      }
    });
  }

  /**
   * Reader route of a chapter that can be read by every role: downloaded with its files, also in a
   * detached work, or listed while the work's source is installed and available. Null otherwise.
   */

  protected thumbnailFailed(link: string): void {
    this.failedThumbnailLinks.update((failed) => new Set([...failed, link]));
  }

  protected readRoute(chapter: Chapter): string | null {
    const row = this.rowStates().get(chapter.id);

    return readableChapterRoute({
      chapter: { ...chapter, id: row?.readId ?? chapter.id },
      work: this.data().manga,
      downloaded: row?.state?.kind === 'downloaded',
      online: this.readableOnline(),
    });
  }

  /** Reader route of another variant of a chapter number: its own download, or online while the source can read it. */
  protected variantRoute(chapter: ReplacedChapter): string | null {
    return readableChapterRoute({
      chapter: { id: chapter.id, sourceId: chapter.sourceId, mangaId: chapter.mangaId, downloaded: chapter.downloaded },
      work: this.data().manga,
      downloaded: this.downloadStates().get(chapter.id)?.kind === 'downloaded',
      online: this.readableOnline(),
    });
  }

  /** Reader route of a chapter a repost replaced: only its downloaded files can still be read. */
  protected replacedRoute(chapter: ReplacedChapter): string | null {
    return chapter.downloaded ? readerRoute({ sourceId: chapter.sourceId, mangaId: chapter.mangaId, chapterId: chapter.id }) : null;
  }

  /** The dialog closed: focus returns to the button that opened it. */
  /** Translation key of a public error code stored on a link or a synchronization result. */
  protected errorKey(code: string | null | undefined): string {
    return errorCodeMessage(code);
  }

  protected closeLinking() {
    this.linking.set(false);
    queueMicrotask(() => this.trackersButton()?.nativeElement.focus());
  }

  /** Marks one chapter read or unread for the signed-in user. */
  protected markChapter(chapter: Chapter, read: boolean) {
    void this.progress.mark(this.chapterIdentity(chapter), read);
  }

  private chapterIdentity(chapter: Chapter) {
    const manga = this.data().manga;

    return { sourceId: chapter.sourceId ?? manga.sourceId, mangaId: chapter.mangaId ?? manga.id, chapterId: chapter.id };
  }

  protected changeStatus(statuses: readonly ChapterStatus[]) {
    this.selectedStatuses.set(statuses);
    this.page.set(1);
  }

  protected changePage(state: PaginatorState) {
    // The page size is kept while the page stays open, also across mangas and refreshes.
    if (state.rows && CHAPTERS_PER_PAGE_OPTIONS.includes(state.rows)) {
      this.chaptersPerPageState.set(state.rows);
    }

    const page = (state.page ?? 0) + 1;

    this.page.set(Math.min(Math.max(1, page), this.pageCount()));
  }

  private downloadSelection(count: number | null | 'all'): readonly Chapter[] {
    if (count === 'all') return this.availableDownloads();
    if (!this.progressReady() || this.progress.marking().size > 0) return [];

    return count === null ? this.unreadDownloads() : this.nextDownloads().slice(0, count);
  }

  private downloadBatch(count: number | null | 'all') {
    if (!this.canDownload()) return;

    const chapters = this.downloadSelection(count);

    if (chapters.length) {
      this.download.emit(chapters.map((chapter) => chapter.id));
    }
  }

  /** Deletes the downloaded files of one chapter after the confirmation. */
  protected async askRemoval(downloadId: string, name: string, local = false) {
    if (this.downloads.removing()) {
      return;
    }

    this.downloads.clearError();
    const accepted = await confirmChapterRemoval(this.confirmation, this.destroyRef, name, local);

    if (accepted && !this.downloads.removing()) {
      const removed = await this.downloads.remove(downloadId);

      // A local chapter leaves the work with its only files, so the chapter list is read again.
      if (removed && local) {
        this.chaptersChanged.emit();
      }
    }
  }

  private verifyItems(chapter: Chapter, state: ChapterDownloadState | undefined, verifying: boolean): MenuItem[] {
    const downloadId = state?.kind === 'downloaded' ? state.downloadId : null;

    if (!this.canVerifyDownloads() || !downloadId) return [];

    return [{ label: String(this.verifyChapterLabel()), disabled: verifying, command: () => void this.verifyChapter(chapter, downloadId) }];
  }

  /**
   * Checks the files of a downloaded chapter against every SHA-256 of its manifest. A mismatch is
   * reported and, when the source can download the chapter, the user may download it again: the
   * current files stay readable until the new download replaces them.
   */
  protected async verifyChapter(chapter: Chapter, downloadId: string) {
    this.verificationState.set(null);
    this.downloads.clearError();

    const result = await this.downloads.verify(downloadId);

    if (!result || this.destroyRef.destroyed) return;

    const name = chapter.name;

    if (result.status === 'VERIFIED') {
      this.verificationState.set({ tone: 'success', key: 'catalog.verifyMatched', params: { name, count: result.pageCount } });

      return;
    }

    if (result.status === 'UNREADABLE') {
      this.verificationState.set({ tone: 'error', key: 'catalog.verifyUnreadable', params: { name } });

      return;
    }

    const pages = result.mismatchedPages.length > 0;
    const params = { name, pages: result.mismatchedPages.join(', '), total: result.pageCount };

    if (this.canDownload() && chapter.availableAtSource !== false) {
      const accepted = await this.confirmation.ask(
        {
          header: 'catalog.verifyMismatchHeader',
          message: pages ? 'catalog.verifyMismatchConfirm' : 'catalog.verifyMetadataMismatchConfirm',
          params,
          accept: 'catalog.verifyRedownload',
          reject: 'catalog.verifyKeep',
        },
        this.destroyRef,
      );

      if (accepted) {
        this.download.emit([latestVersionId(chapter)]);

        return;
      }
    }

    if (!this.destroyRef.destroyed) {
      this.verificationState.set({ tone: 'error', key: pages ? 'catalog.verifyMismatch' : 'catalog.verifyMetadataMismatch', params });
    }
  }

  /** Cancels the unfinished download of one chapter after the confirmation; the job stays in the history. */
  protected async askCancel(jobId: string, name: string) {
    if (this.downloads.cancelling()) {
      return;
    }

    this.downloads.clearError();
    const accepted = await confirmChapterCancellation(this.confirmation, this.destroyRef, name);

    if (accepted && !this.downloads.cancelling()) {
      await this.downloads.cancel(jobId);
    }
  }

  /** Downloads the latest version of a chapter whose files are of a previous version or variant. */
  protected downloadLatest(chapter: Chapter) {
    const id = latestVersionId(chapter);

    if (this.canDownload() && chapter.availableAtSource !== false && !this.downloadStates().has(id)) {
      this.download.emit([id]);
    }
  }

  /** Downloads one version of a chapter number, as chosen in the chapter menu. */
  protected downloadVersion(chapterId: string) {
    if (this.canDownload() && !this.downloadStates().has(chapterId)) {
      this.download.emit([chapterId]);
    }
  }

  protected downloadOne(chapter: Chapter) {
    if (this.canDownload() && chapter.availableAtSource !== false && !this.downloadStates().has(chapter.id)) {
      this.download.emit([chapter.id]);
    }
  }
}

/** The identity the chapters carry, which a detached library work keeps from its source. */
function progressWork(details: Details) {
  const first = details.chapters.find((chapter) => chapter.sourceId && chapter.mangaId);

  return first?.sourceId && first.mangaId
    ? { sourceId: first.sourceId, mangaId: first.mangaId }
    : { sourceId: details.manga.sourceId, mangaId: details.manga.id };
}
