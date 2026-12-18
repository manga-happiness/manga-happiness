import '@angular/compiler';
import { Injector, runInInjectionContext, signal, ɵChangeDetectionScheduler, ɵEffectScheduler } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { expect, it, vi } from 'vitest';
import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import { LibraryApi } from '../../../core/api/library-api.js';
import { LibraryFiltersApi } from '../../../core/api/library-filters-api.js';
import type { LibraryFilterSnapshot } from '../../../core/api/library-filters.models.js';
import { PersonalLibraryApi } from '../../../core/api/personal-library-api.js';
import { ReadingProgressApi } from '../../../core/api/reading-progress-api.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { LibraryEntries } from '../../../core/library/library-entries.js';
import { PersonalCategories } from '../../../core/library/personal-categories.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { LibraryPage } from './library-page.js';

const settle = async () => {
  await Promise.resolve();
  await Promise.resolve();
};

function openLibrary(personal = true, saved: Promise<LibraryFilterSnapshot> = Promise.resolve({})) {
  const page = vi.fn<PersonalLibraryApi['page']>().mockResolvedValue({
    items: [
      { libraryId: 'work', librarySourceId: 'source', title: 'Work', coverUrl: null, serverCategoryIds: [], personalCategoryIds: [] },
    ],
    hasMore: true,
    libraryEmpty: false,
    total: 48,
  });
  const serverPage = vi.fn<LibraryApi['page']>().mockResolvedValue({ items: [], libraryEmpty: false, hasMore: true, total: 48 });
  const filters = vi.fn(() => saved);
  const save = vi.fn<LibraryFiltersApi['save']>().mockResolvedValue({});
  const updatesRevision = signal(0);
  const categories = { reload: vi.fn(async () => []) };
  const injector = Injector.create({
    providers: [
      { provide: ɵEffectScheduler, useFactory: () => ɵEffectScheduler.ɵprov.factory() },
      { provide: ɵChangeDetectionScheduler, useValue: { notify: vi.fn() } },
      { provide: ActivatedRoute, useValue: { snapshot: { data: { personal } } } },
      { provide: AuthSession, useValue: { currentUser: () => ({ id: 'user' }) } },
      { provide: RuntimeStatus, useValue: { updatesRevision, chapterStatusRevision: signal(0) } },
      { provide: LibraryEntries, useValue: { entries: signal([]) } },
      { provide: LibraryApi, useValue: { page: serverPage } },
      { provide: PersonalLibraryApi, useValue: { page } },
      { provide: ReadingProgressApi, useValue: { library: vi.fn(async () => ({})) } },
      { provide: LibraryCategories, useValue: categories },
      { provide: PersonalCategories, useValue: categories },
      { provide: SourceAvailability, useValue: {} },
      { provide: LibraryFiltersApi, useValue: { filters, save } },
    ],
  });
  const component = runInInjectionContext(injector, () => new LibraryPage());
  const flush = () => injector.get(ɵEffectScheduler).flush();

  return { component, flush, injector, updatesRevision, page, serverPage, filters, save };
}

it.each<readonly ChapterStatus[]>([[], ['unread']])(
  'keeps the visible personal page and inclusion dialog on an update with statuses %j',
  async (...statuses) => {
    const { component, injector, flush, page, updatesRevision } = openLibrary();

    try {
      await settle();
      flush();
      component['setText']('Work');
      component['setStatuses'](statuses);
      component['turn'](2, { scrollIntoView: vi.fn() } as unknown as HTMLElement);
      flush();
      await Promise.resolve();
      component['openAdd']('Work');
      page.mockResolvedValueOnce({ items: [], hasMore: false, libraryEmpty: false, total: 24 });
      updatesRevision.set(1);
      flush();
      await Promise.resolve();
      flush();

      const request = page.mock.lastCall!;

      expect(request.slice(0, 4)).toEqual(['Work', [], [], 2]);
      expect(request.slice(5)).toEqual([statuses, true, 'latest-release']);
      expect(component['filters']().page).toBe(2);
      expect(component['addQuery']()).toBe('Work');
      component['closeAdd']();
      component['openAdd']();
      expect(component['addQuery']()).toBe('');
    } finally {
      injector.destroy();
    }
  },
);

it('reads once more after a data change without cancelling the running read or hiding the shown page', async () => {
  const { component, injector, flush, page, updatesRevision } = openLibrary();
  const shown = { items: [], hasMore: false, libraryEmpty: false, total: 0 };

  try {
    await settle();
    flush();
    await settle();
    expect(page).toHaveBeenCalledTimes(1);

    let finish!: (value: typeof shown) => void;

    page.mockImplementationOnce(() => new Promise((complete) => (finish = complete)));
    updatesRevision.set(1);
    flush();
    expect(page).toHaveBeenCalledTimes(2);
    expect(component['loading']()).toBe(false);

    const running = page.mock.calls[1]![4]!;

    updatesRevision.set(2);
    flush();
    updatesRevision.set(3);
    flush();
    expect(running.aborted).toBe(false);
    expect(page).toHaveBeenCalledTimes(2);

    finish(shown);
    await settle();
    await settle();
    expect(page).toHaveBeenCalledTimes(3);
    expect(component['loading']()).toBe(false);
    expect(component['result']()).not.toBeNull();

    page.mockRejectedValueOnce(new Error('offline'));
    updatesRevision.set(4);
    flush();
    await settle();
    await settle();
    expect(component['error']()).toBe('');
    expect(component['result']()).not.toBeNull();
  } finally {
    injector.destroy();
  }
});

it('cancels the running read when the criteria change', async () => {
  const { component, injector, flush, page } = openLibrary();

  try {
    await settle();
    flush();
    await settle();
    page.mockImplementationOnce(() => new Promise(() => undefined));
    component['setText']('Work');
    flush();

    const running = page.mock.lastCall![4]!;

    component['setText']('Other');
    flush();
    expect(running.aborted).toBe(true);
    expect(page.mock.lastCall![0]).toBe('Other');
  } finally {
    injector.destroy();
  }
});

it('waits for restored filters, keeps search and pagination transient, and retries the latest edit', async () => {
  let resolve!: (saved: LibraryFilterSnapshot) => void;
  const saved = new Promise<LibraryFilterSnapshot>((complete) => (resolve = complete));
  const { component, injector, flush, page, save } = openLibrary(true, saved);

  try {
    flush();
    expect(component['loading']()).toBe(true);
    expect(page).not.toHaveBeenCalled();
    resolve({
      statuses: ['started'],
      sort: 'title-desc',
      hideNsfw: false,
      serverCategoryIds: ['server'],
      personalCategoryIds: ['UNCATEGORIZED'],
    });
    await settle();
    flush();
    expect(page.mock.lastCall?.slice(0, 4)).toEqual(['', ['server'], ['UNCATEGORIZED'], 1]);
    expect(page.mock.lastCall?.slice(5)).toEqual([['started'], false, 'title-desc']);

    component['setText']('Work');
    component['turn'](2, { scrollIntoView: vi.fn() } as unknown as HTMLElement);
    flush();
    expect(save).not.toHaveBeenCalled();

    save.mockRejectedValueOnce(new Error('offline'));
    component['setStatuses'](['downloaded']);
    component['clearFilters']();
    await settle();
    expect(component['filterSaveError']()).toBeTruthy();
    await component['flushFilters']();
    expect(save).toHaveBeenLastCalledWith(true, { statuses: [], hideNsfw: true, serverCategoryIds: [], personalCategoryIds: [] });
    expect(component['filters']()).toMatchObject({ sort: 'title-desc', query: '', page: 1 });
  } finally {
    injector.destroy();
  }
});

it('uses the server library view and persists only its supported fields', async () => {
  const { component, injector, flush, filters, page, serverPage, save } = openLibrary(
    false,
    Promise.resolve({ statuses: ['unread'], serverCategoryIds: ['UNCATEGORIZED'] }),
  );

  try {
    await settle();
    flush();
    expect(filters).toHaveBeenCalledWith(false);
    expect(page).not.toHaveBeenCalled();
    expect(serverPage.mock.lastCall?.slice(0, 3)).toEqual(['', ['UNCATEGORIZED'], 1]);
    expect(serverPage.mock.lastCall?.slice(4)).toEqual([['unread'], true]);
    component['clearFilters']();
    expect(save).toHaveBeenCalledWith(false, { statuses: [], hideNsfw: true, serverCategoryIds: [] });
  } finally {
    injector.destroy();
  }
});
