import {
  LucideArrowDownWideNarrow,
  LucideArrowUpNarrowWide,
  LucideDownload,
  LucideEraser,
  LucideLoaderCircle,
  LucidePause,
  LucidePlay,
  LucideRotateCw,
  LucideX,
} from '@lucide/angular';
import { Component, ElementRef, afterRenderEffect, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import type { LogContextKey, LogLevel, LogOrigin, LogRecord } from '../../../core/api/logs.models.js';
import { LOG_CONTEXT_KEYS, LOG_FILTER_TEXT_MAX, LOG_LEVELS, LOG_ORIGINS } from '../../../core/api/logs.models.js';
import { Language } from '../../../core/localization/language.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { LogsFacade } from '../data-access/logs-facade.js';

/** Distance from the newest edge within which the list keeps following new records. */
const FOLLOW_DISTANCE_PX = 48;

/**
 * Administrators read the recent logs of the backend, runner and solver: server-side filters,
 * date order, pause and resume, older records, a view clear local to this tab and the export.
 * Messages are shown as literal text.
 */
@Component({
  selector: 'app-logs-page',
  imports: [
    NgTemplateOutlet,
    FormsModule,
    TranslatePipe,
    ButtonModule,
    LucideArrowDownWideNarrow,
    LucideArrowUpNarrowWide,
    LucideDownload,
    LucideEraser,
    LucideLoaderCircle,
    LucidePause,
    LucidePlay,
    LucideRotateCw,
    LucideX,
  ],
  providers: [LogsFacade],
  templateUrl: './logs-page.html',
  styleUrl: './logs-page.scss',
})
export class LogsPage {
  protected readonly logs = inject(LogsFacade);
  private readonly language = inject(Language);
  private readonly runtime = inject(RuntimeStatus);
  private readonly list = viewChild<ElementRef<HTMLElement>>('list');
  protected readonly levels = LOG_LEVELS;
  protected readonly origins = LOG_ORIGINS;
  protected readonly contextKeys = LOG_CONTEXT_KEYS;
  protected readonly textMax = LOG_FILTER_TEXT_MAX;
  protected readonly contextKey = signal<LogContextKey>('source');
  protected readonly contextValue = signal('');
  /** Whether the list is at its newest edge, so new records keep it there. */
  private following = true;
  private readonly time = computed(
    () =>
      new Intl.DateTimeFormat(this.language.locale(), {
        year: 'numeric',
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit',
        fractionalSecondDigits: 3,
        hourCycle: 'h23',
      }),
  );

  constructor() {
    void this.logs.reload();
    effect(() => {
      const disconnected = this.runtime.connection() === 'connection.disconnected';

      untracked(() => this.logs.connection(disconnected));
    });
    afterRenderEffect(() => {
      this.logs.ordered();
      const order = this.logs.order();
      const list = untracked(() => this.list()?.nativeElement);

      if (list && this.following) {
        list.scrollTop = order === 'desc' ? 0 : list.scrollHeight;
      }
    });
  }

  protected localTime(record: LogRecord): string {
    return this.time().format(new Date(record.at));
  }

  protected entries(values: Readonly<Record<string, string | undefined>>): [string, string][] {
    return Object.entries(values).filter((entry): entry is [string, string] => entry[1] !== undefined);
  }

  protected toggleLevel(level: LogLevel, checked: boolean) {
    const current = this.logs.filter().levels;

    this.logs.setLevels(checked ? [...current, level] : current.filter((value) => value !== level));
  }

  protected toggleOrigin(origin: LogOrigin, checked: boolean) {
    const current = this.logs.filter().origins;

    this.logs.setOrigins(checked ? [...current, origin] : current.filter((value) => value !== origin));
  }

  protected addContext() {
    this.logs.addContext({ key: this.contextKey(), value: this.contextValue() });
    this.contextValue.set('');
  }

  protected toggleOrder() {
    this.following = true;
    this.logs.setOrder(this.logs.order() === 'desc' ? 'asc' : 'desc');
  }

  protected scrolled(list: HTMLElement) {
    const distance = this.logs.order() === 'desc' ? list.scrollTop : list.scrollHeight - list.clientHeight - list.scrollTop;

    this.following = distance < FOLLOW_DISTANCE_PX;
  }
}
