import '@angular/compiler';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { ChapterUpdatesApi } from '../../../core/api/chapter-updates-api.js';
import type { ChapterUpdate, ChapterUpdatePage } from '../../../core/api/chapter-updates.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { fakeAuthSession } from '../../../core/auth/auth-session.fake.js';
import { Language } from '../../../core/localization/language.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { UpdatesPage } from './updates-page.js';

const today = new Date(2026, 10, 30, 14, 32).getTime();
const entry = (id: string, discoveredAt = today): ChapterUpdate => ({
  libraryId: 'work',
  workTitle: 'Obra',
  sourceId: 'source',
  mangaId: 'manga',
  bindingRevision: 1,
  availableAtSource: true,
  coverUrl: null,
  chapterKey: id,
  chapterId: id,
  chapterName: id,
  discoveredAt,
  downloadState: 'NOT_DOWNLOADED',
  statuses: ['unread'],
});

function screen(first: Promise<ChapterUpdatePage>) {
  const page = vi.fn<ChapterUpdatesApi['page']>().mockReturnValueOnce(first);
  const locale = signal('en-US');
  let change!: (discoveries: boolean) => Promise<void>;
  const injector = Injector.create({
    providers: [
      { provide: ChapterUpdatesApi, useValue: { page } },
      { provide: AuthSession, useValue: fakeAuthSession('reader') },
      { provide: Language, useValue: { locale } },
      { provide: SourceAvailability, useValue: { sourceReady: () => true } },
      {
        provide: RuntimeStatus,
        useValue: {
          onChapterUpdatesChange: (listener: typeof change) => {
            change = listener;

            return () => {};
          },
        },
      },
    ],
  });
  const component = runInInjectionContext(injector, () => new UpdatesPage());

  return {
    page,
    locale,
    injector,
    more: () => component['more'](),
    statuses: component['setStatuses'].bind(component),
    groups: component['groups'],
    newCount: component['newCount'],
    accept: () => component['acceptUpdates'](),
    change: (discoveries: boolean) => change(discoveries),
  };
}

it('joins a local day across pages and preserves the server order', async () => {
  const ui = screen(Promise.resolve({ items: [entry('first')], nextCursor: 'cursor' }));

  try {
    ui.page.mockResolvedValueOnce({ items: [entry('second', today - 60_000), entry('yesterday', today - 86_400_000)], nextCursor: null });
    await Promise.resolve();
    await ui.more();
    expect(ui.page.mock.calls[1]?.slice(0, 2)).toEqual(['cursor', []]);
    expect(ui.groups().map(({ entries }) => entries.map((item) => item.chapterId))).toEqual([['first', 'second'], ['yesterday']]);
  } finally {
    ui.injector.destroy();
  }
});

it('counts new chapters without inserting them and refreshes a loaded download in place', async () => {
  const first = entry('first');
  const second = entry('second', today - 60_000);
  const latest = entry('latest', today + 60_000);
  const ui = screen(Promise.resolve({ items: [first], nextCursor: 'first' }));

  try {
    ui.page.mockResolvedValueOnce({ items: [second], nextCursor: null });
    await Promise.resolve();
    await ui.more();
    ui.page
      .mockResolvedValueOnce({ items: [latest, first], nextCursor: 'after-discovery' })
      .mockResolvedValueOnce({ items: [{ ...second, downloadState: 'DOWNLOADED' }], nextCursor: null });
    await ui.change(true);
    expect(ui.newCount()).toBe(1);
    expect(ui.groups()[0]?.entries.map(({ chapterId, downloadState }) => [chapterId, downloadState])).toEqual([
      ['first', 'NOT_DOWNLOADED'],
      ['second', 'DOWNLOADED'],
    ]);

    const completed = { ...first, statuses: ['completed'] } satisfies ChapterUpdate;

    ui.page.mockResolvedValueOnce({ items: [latest, completed, { ...second, downloadState: 'DOWNLOADED' }], nextCursor: null });
    await ui.change(false);
    expect(ui.groups()[0]?.entries[0]?.statuses).toEqual(['completed']);
    expect(ui.newCount()).toBe(1);

    ui.page.mockResolvedValueOnce({ items: [latest, completed], nextCursor: 'another-page' });
    await ui.accept();
    expect(ui.newCount()).toBe(0);
    expect(ui.groups()[0]?.entries[0]?.chapterId).toBe('latest');
    expect(ui.page.mock.lastCall?.[0]).toBeNull();
  } finally {
    ui.injector.destroy();
  }
});

it('resets the cursor on filter change and discards an older response', async () => {
  let resolve!: (page: ChapterUpdatePage) => void;
  const ui = screen(new Promise((done) => (resolve = done)));

  try {
    ui.page.mockResolvedValueOnce({ items: [entry('filtered')], nextCursor: null });
    await ui.statuses(['started']);
    expect(ui.page.mock.calls[1]?.slice(0, 2)).toEqual([null, ['started']]);
    expect(ui.page.mock.calls[0]?.[2]?.aborted).toBe(true);
    resolve({ items: [entry('old')], nextCursor: 'old-cursor' });
    await Promise.resolve();
    expect(ui.groups()[0]?.entries.map((item) => item.chapterId)).toEqual(['filtered']);
  } finally {
    ui.injector.destroy();
  }
});

it('changes the date language without requesting the feed again', async () => {
  const ui = screen(Promise.resolve({ items: [entry('Capítulo 10')], nextCursor: null }));

  try {
    await Promise.resolve();
    expect(ui.groups()[0]?.label).toContain('Monday');
    ui.locale.set('pt-BR');
    expect(ui.groups()[0]?.label).toContain('segunda-feira');
    expect(ui.groups()[0]?.entries[0]?.chapterName).toBe('Capítulo 10');
    expect(ui.page).toHaveBeenCalledTimes(1);
  } finally {
    ui.injector.destroy();
  }
});

it('notices a new version with the same timestamp and refreshes through the prior last page', async () => {
  const first = entry('first');
  const second = entry('second');
  const repost = { ...second, chapterId: 'second-v2' };
  const ui = screen(Promise.resolve({ items: [first], nextCursor: 'first' }));

  try {
    ui.page.mockResolvedValueOnce({ items: [second], nextCursor: null });
    await Promise.resolve();
    await ui.more();

    ui.page
      .mockResolvedValueOnce({ items: [repost], nextCursor: 'repost' })
      .mockResolvedValueOnce({ items: [{ ...first, downloadState: 'DOWNLOADED' }], nextCursor: null });
    await ui.change(true);
    expect(ui.newCount()).toBe(1);
    expect(ui.groups()[0]?.entries.map(({ chapterId, downloadState }) => [chapterId, downloadState])).toEqual([
      ['first', 'DOWNLOADED'],
      ['second', 'NOT_DOWNLOADED'],
    ]);
  } finally {
    ui.injector.destroy();
  }
});
