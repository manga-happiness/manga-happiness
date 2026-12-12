import { LucideCalendarDays } from '@lucide/angular';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import { ChapterUpdatesApi } from '../../../core/api/chapter-updates-api.js';
import type { ChapterUpdate } from '../../../core/api/chapter-updates.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { mangaRoute } from '../../../core/library/manga-route.js';
import { Language } from '../../../core/localization/language.js';
import { readerRoute } from '../../../core/reader/reader-route.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { ChaptersTable, type ChapterTableRow } from '../../../shared/ui/chapters-table/chapters-table.js';
import { groupChaptersByDate } from '../../../shared/ui/chapters-table/group-chapters-by-date.js';
import { UpdateChapterRow } from '../update-chapter-row/update-chapter-row.js';
import { UpcomingReleaseCalendar } from '../upcoming-release-calendar/upcoming-release-calendar.js';

@Component({
  imports: [ChapterStatusFilter, ChaptersTable, LucideCalendarDays, TranslatePipe, UpcomingReleaseCalendar, UpdateChapterRow],
  selector: 'app-updates-page',
  styleUrl: './updates-page.scss',
  templateUrl: './updates-page.html',
})
export class UpdatesPage {
  private readonly api = inject(ChapterUpdatesApi);
  private readonly language = inject(Language);
  private readonly availability = inject(SourceAvailability);
  private readonly items = signal<ChapterUpdate[]>([]);
  private readonly nextCursor = signal<string | null>(null);
  private readonly selected = signal<readonly ChapterStatus[]>([]);
  private readonly loadingState = signal(false);
  private readonly failedState = signal(false);
  private readonly newCountState = signal(0);
  private readonly calendarState = signal(false);
  private visit = new AbortController();
  private first: ChapterUpdate | undefined;
  private last: ChapterUpdate | undefined;
  private requested: 'updates' | 'chapter-status' | undefined;
  private refreshing: AbortSignal | undefined;

  protected readonly loading = this.loadingState.asReadonly();
  protected readonly failed = this.failedState.asReadonly();
  protected readonly newCount = this.newCountState.asReadonly();
  protected readonly calendarOpen = this.calendarState.asReadonly();
  protected readonly statuses = this.selected.asReadonly();
  protected readonly hasMore = computed(() => this.nextCursor() !== null);
  protected readonly rowKey = (item: ChapterUpdate) => JSON.stringify([item.libraryId, item.chapterKey]);
  protected readonly groups = computed(() => groupChaptersByDate(this.items(), (item) => item.discoveredAt, this.language.locale()));
  protected readonly present = (item: ChapterUpdate): ChapterTableRow => {
    const read = item.statuses.includes('completed');
    const readable = item.downloadState === 'DOWNLOADED' || (item.availableAtSource && this.availability.sourceReady(item.sourceId));

    return {
      title: item.workTitle,
      coverUrl: item.coverUrl,
      route: readable ? readerRoute(item) : mangaRoute(item.sourceId, item.libraryId),
      chapterName: item.chapterName,
      read,
      state: read ? 'history.state.read' : item.statuses.includes('started') ? 'progress.inProgress' : 'history.state.unread',
    };
  };

  constructor() {
    const stop = inject(AuthSession).onAuthorizationChange(() => {
      this.calendarState.set(false);
      void this.reset();
    });
    const stopUpdates = inject(RuntimeStatus).onChapterUpdatesChange((discoveries) => this.refreshActions(discoveries));

    inject(DestroyRef).onDestroy(() => {
      stop();
      stopUpdates();
      this.visit.abort();
    });
    void this.reset();
  }

  protected openCalendar() {
    this.calendarState.set(true);
  }

  protected closeCalendar(button: HTMLButtonElement) {
    this.calendarState.set(false);
    button.focus();
  }

  protected setStatuses(statuses: readonly ChapterStatus[]) {
    this.selected.set(statuses);

    return this.reset();
  }

  protected more() {
    const cursor = this.nextCursor();

    if (cursor !== null && !this.loading() && this.refreshing !== this.visit.signal) {
      return this.load(cursor);
    }

    return Promise.resolve();
  }

  protected retry() {
    return this.load(this.nextCursor());
  }

  protected acceptUpdates() {
    return this.reset();
  }

  protected refreshActions(discoveries = false) {
    this.requested = discoveries ? 'updates' : (this.requested ?? 'chapter-status');

    return this.refresh();
  }

  private reset() {
    this.visit.abort();
    this.visit = new AbortController();
    this.items.set([]);
    this.nextCursor.set(null);
    this.newCountState.set(0);
    this.first = undefined;
    this.last = undefined;
    this.requested = undefined;

    return this.load(null);
  }

  private async load(cursor: string | null) {
    const { signal } = this.visit;

    this.loadingState.set(true);
    this.failedState.set(false);

    try {
      const page = await this.api.page(cursor, this.selected(), signal);

      if (!signal.aborted) {
        const existing = cursor === null ? [] : this.items();
        const seen = new Set(existing.map(this.rowKey));

        this.items.set([...existing, ...page.items.filter((item) => !seen.has(this.rowKey(item)))]);
        this.nextCursor.set(page.nextCursor);
        this.first ??= page.items[0];
        this.last = page.items.at(-1) ?? this.last;
      }
    } catch {
      if (!signal.aborted) {
        this.failedState.set(true);
      }
    } finally {
      if (!signal.aborted) {
        this.loadingState.set(false);
        void this.refresh();
      }
    }
  }

  private async refresh() {
    const { signal } = this.visit;

    if (this.loading() || this.refreshing === signal || !this.requested) return;

    this.refreshing = signal;

    try {
      while (this.requested && !signal.aborted) {
        const showNews = this.requested === 'updates' || this.newCount() > 0;

        this.requested = undefined;
        await this.refreshVisible(signal, showNews);
      }
    } finally {
      if (this.refreshing === signal) this.refreshing = undefined;
    }
  }

  private async refreshVisible(signal: AbortSignal, showNews: boolean) {
    const first = this.first;
    const last = this.last;
    const statuses = this.selected();
    const rows: ChapterUpdate[] = [];
    let cursor: string | null = null;
    let reachedLast: boolean;

    try {
      do {
        const page = await this.api.page(cursor, statuses, signal);

        if (signal.aborted) return;

        rows.push(...page.items);
        cursor = page.nextCursor;
        reachedLast = !!last && page.items.some((item) => this.sameVersion(item, last) || item.discoveredAt < last.discoveredAt);
      } while (cursor && !reachedLast && (last !== undefined || (showNews && first === undefined)));
    } catch {
      return;
    }

    const visible = new Map(this.items().map((item) => [this.rowKey(item), item]));
    const anchor = first ? rows.findIndex((item) => this.sameVersion(item, first)) : -1;
    const news = new Set(
      rows
        .filter((item, index) => {
          const previous = visible.get(this.rowKey(item));
          const advanced = previous && previous.chapterId !== item.chapterId;

          return showNews && (advanced || !first || item.discoveredAt > first.discoveredAt || (anchor >= 0 && index < anchor));
        })
        .map(this.rowKey),
    );
    const available = new Map(rows.map((item) => [this.rowKey(item), item]));
    const preserved = Array.from(visible.values()).flatMap((item) => {
      const fresh = available.get(this.rowKey(item));

      if (!fresh) return [];

      return [news.has(this.rowKey(item)) ? { ...item, downloadState: fresh.downloadState, statuses: fresh.statuses } : fresh];
    });
    const additional = rows.filter((item) => !visible.has(this.rowKey(item)) && !news.has(this.rowKey(item)));

    this.newCountState.set(news.size);
    this.items.set(news.size === 0 ? rows : [...preserved, ...additional]);
    this.nextCursor.set(cursor);
    this.first ??= additional[0];
    this.last = rows.at(-1) ?? this.last;
  }

  private sameVersion(left: ChapterUpdate, right: ChapterUpdate) {
    return this.rowKey(left) === this.rowKey(right) && left.discoveredAt === right.discoveredAt && left.chapterId === right.chapterId;
  }
}
