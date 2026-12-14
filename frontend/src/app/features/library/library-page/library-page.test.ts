import '@angular/compiler';
import { Injector, runInInjectionContext, signal, ɵChangeDetectionScheduler, ɵEffectScheduler } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { expect, it, vi } from 'vitest';
import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import { LibraryApi } from '../../../core/api/library-api.js';
import { PersonalLibraryApi } from '../../../core/api/personal-library-api.js';
import { ReadingProgressApi } from '../../../core/api/reading-progress-api.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { LibraryEntries } from '../../../core/library/library-entries.js';
import { NsfwPreference } from '../../../core/library/nsfw-preference.js';
import { PersonalCategories } from '../../../core/library/personal-categories.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { LibraryPage } from './library-page.js';

it.each<readonly ChapterStatus[]>([[], ['unread']])(
  'keeps the visible personal page and inclusion dialog on an update with statuses %j',
  async (...statuses) => {
    const page = vi.fn<PersonalLibraryApi['page']>().mockResolvedValue({
      items: [
        { libraryId: 'work', librarySourceId: 'source', title: 'Work', coverUrl: null, serverCategoryIds: [], personalCategoryIds: [] },
      ],
      hasMore: true,
      libraryEmpty: false,
      total: 48,
    });
    const updatesRevision = signal(0);
    const categories = { reload: vi.fn(async () => []) };
    const injector = Injector.create({
      providers: [
        { provide: ɵEffectScheduler, useFactory: () => ɵEffectScheduler.ɵprov.factory() },
        { provide: ɵChangeDetectionScheduler, useValue: { notify: vi.fn() } },
        { provide: ActivatedRoute, useValue: { snapshot: { data: { personal: true } } } },
        { provide: AuthSession, useValue: {} },
        { provide: RuntimeStatus, useValue: { updatesRevision, chapterStatusRevision: signal(0) } },
        { provide: LibraryEntries, useValue: {} },
        { provide: LibraryApi, useValue: {} },
        { provide: PersonalLibraryApi, useValue: { page } },
        { provide: ReadingProgressApi, useValue: { library: vi.fn(async () => ({})) } },
        { provide: LibraryCategories, useValue: categories },
        { provide: PersonalCategories, useValue: categories },
        { provide: SourceAvailability, useValue: {} },
        { provide: NsfwPreference, useValue: { hide: () => true, load: async () => true } },
      ],
    });
    const flush = () => injector.get(ɵEffectScheduler).flush();

    try {
      const component = runInInjectionContext(injector, () => new LibraryPage());

      await Promise.resolve();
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
