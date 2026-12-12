import { LucideTrash2 } from '@lucide/angular';
import { Component, computed, DestroyRef, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { ReadingHistoryEntry } from '../../../core/api/reading-history.models.js';
import { mangaRoute } from '../../../core/library/manga-route.js';
import { Language } from '../../../core/localization/language.js';
import { readerRoute } from '../../../core/reader/reader-route.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { ChaptersTable, type ChapterTableRow } from '../../../shared/ui/chapters-table/chapters-table.js';
import { groupChaptersByDate } from '../../../shared/ui/chapters-table/group-chapters-by-date.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { HistoryFacade } from '../data-access/history-facade.js';

@Component({
  imports: [LucideTrash2, TranslatePipe, ChaptersTable],
  providers: [HistoryFacade],
  selector: 'app-history-page',
  styleUrl: './history-page.scss',
  templateUrl: './history-page.html',
})
export class HistoryPage {
  protected readonly history = inject(HistoryFacade);
  private readonly language = inject(Language);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly times = computed(() => new Intl.DateTimeFormat(this.language.locale(), { timeStyle: 'short' }));

  readonly groups = computed(() => groupChaptersByDate(this.history.entries(), (entry) => entry.readAt, this.language.locale()));
  protected readonly entryKey = (entry: ReadingHistoryEntry) => entry.libraryId;
  protected readonly present = (entry: ReadingHistoryEntry): ChapterTableRow => ({
    title: entry.title,
    coverUrl: entry.coverUrl,
    route: this.route(entry),
    chapterName: entry.chapterName,
    chapterNumber: entry.chapterNumber,
    read: entry.state === 'read',
    state: this.state(entry),
    ...(entry.position ? { page: entry.position.sourcePage + 1 } : {}),
  });

  constructor() {
    const stop = inject(RuntimeStatus).onReadingHistoryChange(() => this.history.reload());

    this.destroyRef.onDestroy(stop);
    void this.history.reload();
  }

  route(entry: ReadingHistoryEntry) {
    return entry.readable ? readerRoute(entry) : mangaRoute(entry.sourceId, entry.libraryId);
  }

  state(entry: ReadingHistoryEntry) {
    return `history.state.${entry.state}`;
  }

  time(readAt: number) {
    return this.times().format(readAt);
  }

  async remove(entry: ReadingHistoryEntry) {
    if (
      await this.confirmation.ask(
        {
          header: 'history.remove',
          message: 'history.removeMessage',
          params: { title: entry.title },
          accept: 'history.remove',
          reject: 'history.cancel',
        },
        this.destroyRef,
      )
    ) {
      await this.history.remove(entry.libraryId);
    }
  }

  async clear() {
    if (
      await this.confirmation.ask(
        {
          header: 'history.clear',
          message: 'history.clearMessage',
          accept: 'history.clear',
          reject: 'history.cancel',
          destructive: true,
        },
        this.destroyRef,
      )
    ) {
      await this.history.clear();
    }
  }
}
