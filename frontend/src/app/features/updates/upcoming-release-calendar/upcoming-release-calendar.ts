import { LucideChevronLeft, LucideChevronRight, LucideTriangleAlert } from '@lucide/angular';
import { Component, DestroyRef, Injector, afterNextRender, computed, inject, output, signal } from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { MessageModule } from '@openng/optimus-ui/message';
import { SkeletonModule } from '@openng/optimus-ui/skeleton';
import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import { ChapterUpdatesApi } from '../../../core/api/chapter-updates-api.js';
import type { UpcomingRelease } from '../../../core/api/chapter-updates.models.js';
import { mangaRoute } from '../../../core/library/manga-route.js';
import { NsfwPreference } from '../../../core/library/nsfw-preference.js';
import { Language } from '../../../core/localization/language.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { MangaCover } from '../../../shared/ui/manga-cover/manga-cover.js';
import { NsfwToggle } from '../../../shared/ui/nsfw-toggle/nsfw-toggle.js';
import { calendarWindow, dayKey, daysOfMonth, groupReleases, releasesByDay, shiftMonth, upcomingDays } from './calendar-dates.js';

/** One marker per release of a day, up to three. */
const markerSlots = [0, 1, 2];

/** Without a selected date the list shows the releases of today and the next 7 days. */
const UPCOMING_DAYS = 8;

@Component({
  imports: [
    ChapterStatusFilter,
    DialogModule,
    LucideChevronLeft,
    LucideChevronRight,
    LucideTriangleAlert,
    MangaCover,
    MessageModule,
    NgTemplateOutlet,
    NsfwToggle,
    RouterLink,
    SkeletonModule,
    TranslatePipe,
  ],
  selector: 'app-upcoming-release-calendar',
  styleUrl: './upcoming-release-calendar.scss',
  templateUrl: './upcoming-release-calendar.html',
})
export class UpcomingReleaseCalendar {
  readonly closed = output();
  private readonly api = inject(ChapterUpdatesApi);
  private readonly preference = inject(NsfwPreference);
  private readonly language = inject(Language);
  private readonly injector = inject(Injector);
  private readonly opened = new Date();
  private readonly window = calendarWindow(this.opened);
  private readonly upcoming = upcomingDays(this.opened, UPCOMING_DAYS);
  private readonly upcomingKeys = new Set(this.upcoming.map(dayKey));
  private readonly month = signal(this.window.firstMonth);
  private readonly releases = signal<readonly UpcomingRelease[]>([]);
  private readonly loadState = signal<'loading' | 'ready' | 'failed'>('loading');
  private readonly preferenceState = signal<boolean | undefined>(undefined);
  private readonly selected = signal<readonly ChapterStatus[]>([]);
  private readonly selectedDayState = signal<Date | null>(null);
  private request = new AbortController();

  protected readonly route = mangaRoute;
  protected readonly today = this.window.today;
  protected readonly state = this.loadState.asReadonly();
  protected readonly hideNsfw = this.preferenceState.asReadonly();
  protected readonly statuses = this.selected.asReadonly();
  protected readonly selectedDay = this.selectedDayState.asReadonly();
  protected readonly selectedKey = computed(() => {
    const selected = this.selectedDay();

    return selected ? dayKey(selected) : null;
  });
  protected readonly canGoBack = computed(() => this.month() > this.window.firstMonth);
  protected readonly canGoForward = computed(() => this.month() < this.window.lastMonth);
  protected readonly monthLabel = computed(() =>
    new Intl.DateTimeFormat(this.language.locale(), { month: 'long', year: 'numeric' }).format(this.month()),
  );
  protected readonly weekdays = computed(() => {
    const format = new Intl.DateTimeFormat(this.language.locale(), { weekday: 'short' });

    return Array.from({ length: 7 }, (_, index) => format.format(new Date(2024, 0, 7 + index)));
  });
  protected readonly dayLabel = computed(() => new Intl.DateTimeFormat(this.language.locale(), { dateStyle: 'full' }));
  private readonly monthlyReleases = computed(() => groupReleases(this.releases(), this.month()));
  protected readonly selectedReleases = computed(() => this.monthlyReleases().get(this.selectedKey() ?? '')?.items ?? []);
  protected readonly upcomingReleases = computed(() => releasesByDay(this.releases(), this.upcoming));
  protected readonly days = computed(() =>
    daysOfMonth(this.month()).map((date) => {
      const key = dayKey(date);
      const count = this.monthlyReleases().get(key)?.items.length ?? 0;

      return {
        date,
        key,
        column: date.getDay() + 1,
        hasReleases: count > 0,
        markers: markerSlots.slice(0, count),
        upcoming: this.selectedKey() === null && this.upcomingKeys.has(key),
      };
    }),
  );

  constructor() {
    inject(DestroyRef).onDestroy(() => this.request.abort());
    void this.initialize();
  }

  protected navigate(offset: -1 | 1) {
    const next = shiftMonth(this.month(), offset);

    if (next >= this.window.firstMonth && next <= this.window.lastMonth) {
      this.month.set(next);
      this.selectedDayState.set(null);
    }
  }

  /** Selects [date]; selecting the selected date again returns to the next days. */
  protected selectDay(date: Date, heading?: HTMLElement) {
    this.selectedDayState.set(dayKey(date) === this.selectedKey() ? null : date);

    if (heading) {
      afterNextRender(
        () => {
          heading.focus({ preventScroll: true });
          heading.scrollIntoView({ block: 'nearest' });
        },
        { injector: this.injector },
      );
    }
  }

  protected setHideNsfw(hide: boolean) {
    this.preferenceState.set(hide);
    void this.load();
  }

  protected setStatuses(statuses: readonly ChapterStatus[]) {
    this.selected.set(statuses);
    void this.load();
  }

  protected async load() {
    const hideNsfw = this.preferenceState();

    if (hideNsfw === undefined) return;
    this.request.abort();
    this.request = new AbortController();
    const { signal: request } = this.request;

    this.loadState.set('loading');
    this.releases.set([]);

    try {
      const result = await this.api.calendar(this.window.from, this.window.until, hideNsfw, this.selected(), request);

      if (!request.aborted) {
        this.releases.set(result.items);
        this.loadState.set('ready');
      }
    } catch {
      if (!request.aborted) this.loadState.set('failed');
    }
  }

  private async initialize() {
    const { signal: opening } = this.request;
    const hideNsfw = await this.preference.load();

    if (opening.aborted) return;
    this.preferenceState.set(hideNsfw);
    await this.load();
  }
}
