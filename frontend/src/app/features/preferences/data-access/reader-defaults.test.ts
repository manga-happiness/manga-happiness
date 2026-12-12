import '@angular/compiler';
import { HttpClient } from '@angular/common/http';
import { Injector } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { ReaderPreferencesApi } from '../../../core/api/reader-preferences-api.js';
import { DEFAULT_READER_OPTIONS } from '../../../core/api/reader.models.js';
import type { ReaderOptions } from '../../../core/api/reader.models.js';
import { PAGE_FORM_SAVE } from '../../../shared/ui/page-form.js';
import { preferencesPageFormProviders } from './preferences-page-form.js';
import { ReaderDefaults } from './reader-defaults.js';

function harness(api: Record<string, unknown>) {
  const injector = Injector.create({ providers: [ReaderDefaults, { provide: ReaderPreferencesApi, useValue: api }] });

  return { defaults: injector.get(ReaderDefaults), injector };
}

it('keeps edits as a draft until the page confirms what it saved', async () => {
  const saveDefaults = vi.fn();
  const { defaults, injector } = harness({ defaults: vi.fn(async () => DEFAULT_READER_OPTIONS), saveDefaults });

  try {
    await defaults.load();
    expect(defaults.loaded()).toBe(true);
    defaults.edit({ doublePage: true, doublePageStart: 2 });
    expect(defaults.draft()).toEqual({ ...DEFAULT_READER_OPTIONS, doublePage: true, doublePageStart: 2 });
    expect(defaults.confirmed()).toEqual(DEFAULT_READER_OPTIONS);
    expect(saveDefaults).not.toHaveBeenCalled();
    defaults.confirm({ ...DEFAULT_READER_OPTIONS, mode: 'vertical' });
    expect(defaults.confirmed().mode).toBe('vertical');
    expect(defaults.draft().mode).toBe('vertical');
  } finally {
    injector.destroy();
  }
});

it('saves the "Leitor" page through the reader defaults endpoint in one request', async () => {
  const saveDefaults = vi.fn(async (value: ReaderOptions) => value);
  const injector = Injector.create({
    providers: [
      ...preferencesPageFormProviders,
      { provide: ReaderPreferencesApi, useValue: { saveDefaults } },
      { provide: HttpClient, useValue: {} },
    ],
  });
  const write = injector.get(PAGE_FORM_SAVE);
  const options = { ...DEFAULT_READER_OPTIONS, fit: 'width' as const };

  try {
    await expect(write('reader', { reader: options })).resolves.toEqual({ reader: options });
    expect(saveDefaults).toHaveBeenCalledExactlyOnceWith(options);
  } finally {
    injector.destroy();
  }
});

it('discards every customization and reports how many', async () => {
  const useDefaultEverywhere = vi.fn(async () => ({ deleted: 3 }));
  const { defaults, injector } = harness({ useDefaultEverywhere });

  try {
    await defaults.discardCustomizations();
    expect(useDefaultEverywhere).toHaveBeenCalledTimes(1);
    expect(defaults.discarded()).toBe(3);
  } finally {
    injector.destroy();
  }
});
