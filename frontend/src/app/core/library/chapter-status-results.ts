import { Injectable, computed, effect, inject, signal, untracked } from '@angular/core';
import type { Signal } from '@angular/core';
import { ChapterStatusApi } from '../api/chapter-status-api.js';
import type { ChapterStatus, StatusLookup } from '../api/chapter-status.models.js';
import { AuthSession } from '../auth/auth-session.js';
import { RuntimeStatus } from '../runtime-status/runtime-status.js';

export type StatusRow<T> = { item: T; lookup: StatusLookup | null };
export type StatusFeedback = { pending(): boolean; failed(): boolean; retry(): void };

@Injectable({ providedIn: 'root' })
export class ChapterStatusResults {
  private readonly api = inject(ChapterStatusApi);
  private readonly auth = inject(AuthSession);
  private readonly runtime = inject(RuntimeStatus);

  list<T>(items: Signal<readonly T[]>, lookup: (item: T) => StatusLookup | null) {
    const selected = signal<readonly ChapterStatus[]>([]);

    return {
      selected,
      ...this.follow(
        computed(() => items().map((item) => ({ item, lookup: lookup(item) }))),
        selected,
      ),
    };
  }

  follow<T>(rows: Signal<readonly StatusRow<T>[]>, selected: Signal<readonly ChapterStatus[]>) {
    const response = signal<{ rows: readonly StatusRow<T>[]; user: string; revision: number; statuses: ChapterStatus[][] | null } | null>(
      null,
    );
    const refreshes = signal(0);
    const readValues = () => {
      const value = response();

      return value?.rows === rows() && value.user === this.auth.currentUser()?.id && value.revision === this.runtime.chapterStatusRevision()
        ? value
        : null;
    };
    const enabled = computed(() => selected().length > 0);

    effect((onCleanup) => {
      const currentRows = rows();
      const user = this.auth.currentUser()?.id;
      const revision = this.runtime.chapterStatusRevision();
      const active = enabled();

      refreshes();

      if (!user || !active) return;
      const controller = new AbortController();

      onCleanup(() => controller.abort());
      const lookups = currentRows.flatMap(({ lookup }) => (lookup ? [lookup] : []));

      void untracked(async () => {
        try {
          const result = await this.api.resolve(lookups, controller.signal);
          let index = 0;
          const statuses = currentRows.map(({ lookup }) => (lookup ? (result[index++] ?? []) : []));

          if (!controller.signal.aborted) response.set({ rows: currentRows, user, revision, statuses });
        } catch {
          if (!controller.signal.aborted) response.set({ rows: currentRows, user, revision, statuses: null });
        }
      });
    });

    return {
      matches: computed(() => {
        const selection = selected();

        if (!selection.length) return rows().map(({ item }) => item);

        const byRow = readValues()?.statuses;

        return rows().flatMap(({ item }, index) => (byRow?.[index]?.some((status) => selection.includes(status)) ? [item] : []));
      }),
      pending: () => selected().length > 0 && !readValues(),
      failed: () => selected().length > 0 && readValues()?.statuses === null,
      retry: () => {
        response.set(null);
        refreshes.update((value) => value + 1);
      },
    };
  }
}
