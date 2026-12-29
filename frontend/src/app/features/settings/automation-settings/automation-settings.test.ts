import '@angular/compiler';
import { HttpClient } from '@angular/common/http';
import { of, throwError } from 'rxjs';
import { Injector, runInInjectionContext, type WritableSignal } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type {
  AutomaticDownloads,
  AutomaticRemoval,
  AutomaticCheckSettings,
  ChapterChecks,
  Readahead,
  RepositoryRefreshes,
} from '../../../core/api/automation.models.js';
import type { CategoryRule } from '../../../core/api/categories.models.js';
import { ChapterCheckSettingsForm } from '../chapter-check-settings-form/chapter-check-settings-form.js';
import { PageForm } from '../../../shared/ui/page-form.js';
import { settingsPageFormProviders } from '../data-access/page-settings-form.js';
import { ChapterChecksState } from '../data-access/chapter-checks.js';
import { RepositoryRefreshesState } from '../data-access/repository-refreshes.js';
import { DefaultCategoriesForm } from '../default-categories-form/default-categories-form.js';
import { RepositoryRefreshSettingsForm } from '../repository-refresh-settings-form/repository-refresh-settings-form.js';
import { AutomationSettings } from './automation-settings.js';

const rule = { include: [], exclude: [] };
const automatic: AutomaticCheckSettings = {
  enabled: true,
  cron: '0 */12 * * *',
  skipUnread: true,
  skipNotStarted: true,
  skipCompleted: true,
  skipCancelled: true,
  skipHiatus: true,
};
const checks: ChapterChecks = { ...automatic, nextFires: [10], rule, running: null, latest: null };
const refreshes: RepositoryRefreshes = {
  intervalHours: 24,
  updateSources: true,
  nextScheduledAt: 20,
  updatesWaiting: false,
  running: null,
  latest: null,
};
const downloads: AutomaticDownloads = { downloadNew: true, skipDuplicates: true, rule };
const readahead = { count: 2, includeOnline: false, skipRead: true, rule } as const;
const removal: AutomaticRemoval = {
  afterMarkedRead: false,
  afterReading: 'DISABLED',
  offset: 0,
  users: [],
  trackerMayRemove: false,
  removeUnavailable: false,
  disabledReason: null,
  rule,
  candidates: [],
};

interface Form {
  loaded(): boolean;
}

function open<T extends object>(create: () => object) {
  const api = {
    checks: vi.fn(async () => checks),
    downloads: vi.fn(async () => downloads),
    readahead: vi.fn(async () => readahead),
    removal: vi.fn(async () => removal),
    repositoryRefreshes: vi.fn(async () => refreshes),
    defaultCategories: vi.fn(async () => ({ categoryIds: ['cat-weekly'] })),
  };
  const put = vi.fn((_url: string, body: Record<string, unknown>) => of(body));
  const injector = Injector.create({
    providers: [
      ...settingsPageFormProviders,
      ChapterChecksState,
      RepositoryRefreshesState,
      { provide: AutomationApi, useValue: api },
      { provide: HttpClient, useValue: { put } },
    ],
  });
  const form = runInInjectionContext(injector, create) as Form & T;

  return { form, api, put, save: injector.get(PageForm), ready: () => vi.waitFor(() => expect(form.loaded()).toBe(true)) };
}

type DownloadsForm = {
  downloads: WritableSignal<AutomaticDownloads>;
  readahead: WritableSignal<Readahead>;
  removal: WritableSignal<AutomaticRemoval>;
  valid(): boolean;
};

const openDownloads = () => open<DownloadsForm>(() => new AutomationSettings());

it('loads only the download automations and saves all the drafts in one request', async () => {
  const { form, api, put, ready, save } = openDownloads();

  await ready();
  expect(api.checks).not.toHaveBeenCalled();
  expect(api.repositoryRefreshes).not.toHaveBeenCalled();
  expect(api.defaultCategories).not.toHaveBeenCalled();
  form.removal.set({ ...removal, afterMarkedRead: true });
  expect(put).not.toHaveBeenCalled();
  await save.save('downloads');

  expect(put).toHaveBeenCalledExactlyOnceWith('api/settings/pages/downloads', {
    downloads,
    readahead,
    removal: expect.objectContaining({ afterMarkedRead: true }),
  });
  expect(save.outcome()?.error).toBe('');
});

it('keeps every draft after a failed save and resubmits the same changes', async () => {
  const { form, put, ready, save } = openDownloads();

  await ready();
  const excluded = { include: [], exclude: ['cat-weekly'] };
  const removalDraft = { ...removal, afterMarkedRead: true };

  put.mockReturnValueOnce(throwError(() => new Error('offline')));
  form.downloads.set({ ...downloads, downloadNew: false });
  form.readahead.set({ ...readahead, count: 5, rule: excluded });
  form.removal.set(removalDraft);
  await save.save('downloads');

  expect(put).toHaveBeenCalledTimes(1);
  expect(form.readahead()).toMatchObject({ count: 5, rule: excluded });
  expect(form.removal()).toEqual(removalDraft);
  expect(save.outcome()?.error).toBeTruthy();

  await save.save('downloads');

  expect(put).toHaveBeenCalledTimes(2);
  expect(put.mock.calls[1]).toEqual(put.mock.calls[0]);
  expect(save.outcome()?.error).toBe('');
});

it('does not save the removal rule after reading without users', async () => {
  const { form, put, ready, save } = openDownloads();

  await ready();
  form.removal.set({ ...removal, afterReading: 'USERS', users: [] });
  expect(form.valid()).toBe(false);
  await save.save('downloads');
  expect(put).not.toHaveBeenCalled();
});

it('saves the automatic updates and rule together and applies the returned state', async () => {
  const { form, api, put, ready, save } = open<{
    automatic: WritableSignal<AutomaticCheckSettings>;
    checkRule: WritableSignal<CategoryRule>;
    checks: ChapterChecksState;
  }>(() => new ChapterCheckSettingsForm());

  await ready();
  expect(form.checks.checks()).toBe(checks);
  const rule = { include: ['cat-weekly'], exclude: [] };
  const changed = { ...automatic, cron: '0 6 * * *', skipHiatus: false };
  const result = { ...checks, ...changed, rule };

  put.mockReturnValueOnce(of({ checks: result }));
  form.automatic.set({ ...changed, cron: ' 0 6 * * * ' });
  form.checkRule.set(rule);
  await save.save('chapter-updates');
  expect(put).toHaveBeenCalledExactlyOnceWith('api/settings/pages/chapter-updates', { automatic: changed, rule });
  expect(api.downloads).not.toHaveBeenCalled();
  expect(form.checks.checks()).toEqual(result);
});

it('sends a disabled repository refresh interval as null and applies the returned status', async () => {
  const { form, api, put, ready, save } = open<{ interval: WritableSignal<string>; refreshes: RepositoryRefreshesState }>(
    () => new RepositoryRefreshSettingsForm(),
  );

  await ready();
  expect(form.refreshes.refreshes()).toBe(refreshes);
  put.mockReturnValueOnce(of({ repositories: { ...refreshes, intervalHours: null } }));
  form.interval.set('off');
  await save.save('catalog');

  expect(put).toHaveBeenCalledExactlyOnceWith('api/settings/pages/catalog', {
    repositories: { intervalHours: null, updateSources: true },
  });
  expect(api.checks).not.toHaveBeenCalled();
  expect(form.refreshes.refreshes()?.intervalHours).toBeNull();
});

it('saves whether the scheduled refresh also updates the installed sources', async () => {
  const { form, put, ready, save } = open<{ updateSources: WritableSignal<boolean>; refreshes: RepositoryRefreshesState }>(
    () => new RepositoryRefreshSettingsForm(),
  );

  await ready();
  expect(form.updateSources()).toBe(true);
  put.mockReturnValueOnce(of({ repositories: { ...refreshes, updateSources: false } }));
  form.updateSources.set(false);
  await save.save('catalog');

  expect(put).toHaveBeenCalledExactlyOnceWith('api/settings/pages/catalog', { repositories: { intervalHours: 24, updateSources: false } });
  expect(form.updateSources()).toBe(false);
  expect(form.refreshes.refreshes()?.updateSources).toBe(false);
});

it('updates the default category draft without sending it until the page is saved', async () => {
  const { form, api, put, ready, save } = open<{ selected: WritableSignal<readonly string[]> }>(() => new DefaultCategoriesForm());

  await ready();
  expect(form.selected()).toEqual(['cat-weekly']);
  form.selected.set([]);
  expect(put).not.toHaveBeenCalled();
  await save.save('library');

  expect(put).toHaveBeenCalledExactlyOnceWith('api/settings/pages/library', { categories: { categoryIds: [] } });
  expect(api.downloads).not.toHaveBeenCalled();
  expect(api.checks).not.toHaveBeenCalled();
});
