import '@angular/compiler';
import { HttpClient } from '@angular/common/http';
import { of } from 'rxjs';
import { Injector, runInInjectionContext } from '@angular/core';
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
import { BackupsApi } from '../../../core/api/backups-api.js';
import type { BackupOverview, BackupSettingsDraft } from '../../../core/api/backups.models.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { PageForm } from '../../../shared/ui/page-form.js';
import { settingsPageFormProviders } from '../data-access/page-settings-form.js';
import { BackupsState } from '../data-access/backups.js';
import { BackupSettings } from './backup-settings.js';

const overview: BackupOverview = {
  groups: [
    { id: 'settings', requires: [] },
    { id: 'server-library', requires: [] },
    { id: 'personal-libraries', requires: ['server-library', 'users'] },
    { id: 'users', requires: [] },
    { id: 'secrets', requires: [] },
  ],
  settings: {
    groups: ['settings', 'server-library', 'personal-libraries', 'users'],
    intervalHours: 24,
    usePassword: false,
    enabled: false,
    disabledReason: null,
    retention: 5,
    lastRunAt: null,
    nextRunAt: null,
  },
  passwordSet: false,
  lastFailure: null,
  backups: [],
};

/** The protected members the template uses, reached for the test. */
interface Tab {
  manual(): string[];
  manualPassword: { set(value: string): void };
  schedulePassword: { set(value: string): void; (): string };
  schedule(): BackupSettingsDraft | null;
  secretsReadable(): boolean;
  scheduleValid(): boolean;
  toggleManual(group: string, checked: boolean): void;
  toggleScheduled(group: string, checked: boolean): void;
  editSchedule(patch: Partial<BackupSettingsDraft>): void;
  create(): void;
}

async function open(value: BackupOverview = overview) {
  const api = {
    overview: vi.fn(async () => value),
    create: vi.fn(async () => ({})),
    downloadUrl: (id: string) => `api/backups/files/${id}`,
  };
  const put = vi.fn((_path: string, draft: { schedule: BackupSettingsDraft; password: { mode: string } }) =>
    of({ schedule: { ...value.settings, ...draft.schedule }, passwordSet: draft.password.mode === 'REPLACE' }),
  );
  let notify = () => {};
  const injector = Injector.create({
    providers: [
      BackupsState,
      ...settingsPageFormProviders,
      { provide: HttpClient, useValue: { put } },
      { provide: BackupsApi, useValue: api },
      {
        provide: RuntimeStatus,
        useValue: {
          onBackupChange: (listener: () => void) => {
            notify = listener;

            return () => {};
          },
        },
      },
      { provide: Confirmation, useValue: { ask: vi.fn(async () => true) } },
    ],
  });
  const tab = runInInjectionContext(injector, () => new BackupSettings()) as unknown as Tab;

  await vi.waitFor(() => expect(tab.schedule()).not.toBeNull());

  return { api, tab, put, form: injector.get(PageForm), changed: () => notify() };
}

it('starts from the server and drops dependents in both selections, users included', async () => {
  const { tab } = await open();

  expect(tab.manual()).toEqual(['settings', 'server-library', 'personal-libraries', 'users']);
  tab.toggleManual('server-library', false);
  expect(tab.manual()).toEqual(['settings', 'users']);
  tab.toggleScheduled('server-library', false);
  expect(tab.schedule()?.groups).toEqual(['settings', 'users']);
  tab.toggleScheduled('server-library', true);
  expect(tab.schedule()?.groups).toEqual(['settings', 'server-library', 'users']);
  tab.toggleManual('users', false);
  expect(tab.manual()).toEqual(['settings']);
  tab.toggleScheduled('users', false);
  tab.toggleScheduled('settings', false);
  expect(tab.schedule()?.groups).toEqual(['server-library']);
  tab.toggleScheduled('server-library', false);
  expect(tab.scheduleValid()).toBe(false);
});

it('warns about readable secrets without a password and still creates the backup', async () => {
  const { api, tab } = await open();

  expect(tab.secretsReadable()).toBe(false);
  tab.toggleManual('secrets', true);
  expect(tab.secretsReadable()).toBe(true);
  tab.create();
  await vi.waitFor(() =>
    expect(api.create).toHaveBeenCalledWith(['settings', 'server-library', 'personal-libraries', 'users', 'secrets'], null),
  );
});

it('sends the password of a manual backup with it, exactly as typed', async () => {
  const { api, tab } = await open();

  tab.toggleManual('secrets', true);
  tab.manualPassword.set('  senha com espaços ');
  expect(tab.secretsReadable()).toBe(false);
  tab.create();
  await vi.waitFor(() => expect(api.create).toHaveBeenCalledWith(expect.any(Array), '  senha com espaços '));
});

it('offers all three backup sections as links and keeps their focus targets', () => {
  const template = readFileSync(new URL('./backup-settings.html', import.meta.url), 'utf8');

  for (const id of ['manual', 'automatic', 'restore']) {
    expect(template).toContain(`fragment="${id}"`);
    expect(template).toContain(`id="${id}" tabindex="-1"`);
  }

  expect(template).not.toContain('<p-tabs');
});

it('saves the automatic backup password as typed with the schedule and clears it after success', async () => {
  const { put, tab, form } = await open();

  tab.schedulePassword.set('  backup password ');
  tab.editSchedule({ enabled: true, usePassword: true });
  expect(put).not.toHaveBeenCalled();
  await form.save('backup');

  expect(put).toHaveBeenCalledExactlyOnceWith('api/settings/pages/backup', {
    schedule: expect.objectContaining({ enabled: true, usePassword: true }),
    password: { mode: 'REPLACE', value: '  backup password ' },
  });
  expect(tab.schedulePassword()).toBe('');
});

it('validates the interval and the rotating retention (at least one) before saving the schedule', async () => {
  const { put, tab, form } = await open();

  expect(tab.schedule()?.retention).toBe(5);
  tab.editSchedule({ intervalHours: 721 });
  expect(tab.scheduleValid()).toBe(false);
  await form.save('backup');
  expect(put).not.toHaveBeenCalled();
  tab.editSchedule({ intervalHours: 12, retention: 0 });
  expect(tab.scheduleValid()).toBe(false);
  tab.editSchedule({ retention: 1, enabled: true });
  await form.save('backup');
  expect(put).toHaveBeenCalledExactlyOnceWith('api/settings/pages/backup', {
    schedule: expect.objectContaining({ intervalHours: 12, retention: 1, enabled: true }),
    password: { mode: 'KEEP' },
  });
});

it('reloads when the event stream reports a backup change', async () => {
  const { api, changed } = await open();
  const calls = api.overview.mock.calls.length;

  changed();
  await vi.waitFor(() => expect(api.overview.mock.calls.length).toBeGreaterThan(calls));
});

it('only uses keyboard-reachable controls for actions', () => {
  for (const file of [
    'backup-settings.html',
    '../../restore/restore-page/restore-page.html',
    '../../../shared/ui/chapter-assignment-table/chapter-assignment-table.html',
  ]) {
    const template = readFileSync(new URL(file, import.meta.url), 'utf8');

    for (const match of template.matchAll(/<(\w[\w-]*)\b[^<>]*\(click\)=/g)) {
      expect(['button', 'a']).toContain(match[1]);
    }
  }
});
