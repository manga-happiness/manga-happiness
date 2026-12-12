import '@angular/compiler';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
import type { ReadingHistoryEntry } from '../../../core/api/reading-history.models.js';
import { Language } from '../../../core/localization/language.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { HistoryFacade } from '../data-access/history-facade.js';
import { HistoryPage } from './history-page.js';

function entry(libraryId: string, readAt: number, state: ReadingHistoryEntry['state']): ReadingHistoryEntry {
  return {
    libraryId,
    title: 'Obra',
    coverUrl: null,
    sourceId: 'source',
    mangaId: '42',
    chapterId: '10',
    chapterName: 'Capítulo dez',
    chapterNumber: '10',
    readAt,
    state,
    position: state === 'reading' ? { sourcePage: 7, imageIndex: 7, part: 1 } : null,
    readable: state !== 'unread',
  };
}

function page() {
  const entries = signal<ReadingHistoryEntry[]>([]);
  const history = {
    entries,
    reload: vi.fn(async () => {}),
    remove: vi.fn(async (id: string) => entries.update((all) => all.filter((item) => item.libraryId !== id))),
    clear: vi.fn(async () => entries.set([])),
  };
  const locale = signal('en-US');
  const confirmation = { ask: vi.fn(async () => true) };
  const stop = vi.fn();
  const subscribe = vi.fn<(listener: () => void) => () => void>().mockReturnValue(stop);
  const injector = Injector.create({
    providers: [
      { provide: HistoryFacade, useValue: history },
      { provide: Language, useValue: { locale } },
      { provide: Confirmation, useValue: confirmation },
      { provide: RuntimeStatus, useValue: { onReadingHistoryChange: subscribe } },
    ],
  });

  return {
    component: runInInjectionContext(injector, () => new HistoryPage()),
    entries,
    injector,
    locale,
    history,
    confirmation,
    subscribe,
  };
}

it('combines adjacent pages into local date groups without reordering them', () => {
  const { component, entries, injector } = page();
  const today = new Date(2026, 10, 30, 14, 32).getTime();
  const yesterday = new Date(2026, 10, 29, 10, 0).getTime();

  try {
    entries.set([entry('latest', today, 'read')]);
    expect(component.groups()).toHaveLength(1);
    entries.update((shown) => [...shown, entry('older', today - 60_000, 'reading'), entry('yesterday', yesterday, 'unread')]);
    expect(component.groups().map((group) => group.entries.map(({ libraryId }) => libraryId))).toEqual([
      ['latest', 'older'],
      ['yesterday'],
    ]);
  } finally {
    injector.destroy();
  }
});

it('presents the three reading states and opens the reader or the stable library work', () => {
  const { component, injector } = page();
  const read = entry('done', 1, 'read');
  const partial = entry('in-progress', 2, 'reading');
  const unread = entry('lib/work', 3, 'unread');

  try {
    expect([read, partial, unread].map((item) => component.state(item))).toEqual([
      'history.state.read',
      'history.state.reading',
      'history.state.unread',
    ]);
    expect(component.route(read)).toBe('/read/source/42/10');
    expect(component.route(partial)).toBe('/read/source/42/10');
    expect(component.route(unread)).toBe('/manga/source/lib%2Fwork');
    const template = readFileSync(new URL('../../../shared/ui/chapters-table/chapters-table.html', import.meta.url), 'utf8');

    expect(template).toContain('lucideCheck');
    expect(component['present'](partial).page).toBe(8);
  } finally {
    injector.destroy();
  }
});

it('keeps declined removals, removes confirmed entries and uses a destructive clear confirmation', async () => {
  const { component, entries, injector, confirmation } = page();
  const first = entry('first', 1, 'read');
  const second = entry('second', 2, 'reading');

  try {
    entries.set([first, second]);
    confirmation.ask.mockResolvedValueOnce(false);
    await component.remove(first);
    expect(entries()).toEqual([first, second]);
    await component.remove(first);
    expect(entries()).toEqual([second]);
    expect(confirmation.ask).toHaveBeenLastCalledWith(expect.objectContaining({ message: 'history.removeMessage' }), expect.anything());
    await component.clear();
    expect(entries()).toEqual([]);
    expect(confirmation.ask).toHaveBeenLastCalledWith(expect.objectContaining({ destructive: true }), expect.anything());
  } finally {
    injector.destroy();
  }
});

it('reloads the first page when a reading history event arrives', () => {
  const { history, injector, subscribe } = page();

  try {
    expect(history.reload).toHaveBeenCalledTimes(1);
    subscribe.mock.calls[0]![0]();
    expect(history.reload).toHaveBeenCalledTimes(2);
  } finally {
    injector.destroy();
  }
});

it('formats the groups and times in the selected language while retaining editorial titles', () => {
  const { component, entries, injector, locale } = page();
  const readAt = new Date(2026, 10, 30, 14, 32).getTime();

  try {
    entries.set([entry('work', readAt, 'read')]);
    expect(component.groups()[0]!.label).toContain('Monday');
    expect(component.time(readAt)).toContain('2:32');
    locale.set('pt-BR');
    expect(component.groups()[0]!.label).toContain('segunda-feira');
    expect(component.time(readAt)).toBe('14:32');
    expect(component.groups()[0]!.entries[0]!.title).toBe('Obra');
    expect(component.groups()[0]!.entries[0]!.chapterName).toBe('Capítulo dez');
  } finally {
    injector.destroy();
  }
});
