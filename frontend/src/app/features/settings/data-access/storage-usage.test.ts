import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { TranslateService, provideTranslateService } from '@ngx-translate/core';
import { describe, expect, it, vi } from 'vitest';
import english from '../../../../i18n/en-us.json';
import portuguese from '../../../../i18n/pt-br.json';
import { StorageApi } from '../../../core/api/storage-api.js';
import type { StorageCleanup, StorageUsage as Usage } from '../../../core/api/storage.models.js';
import { Language } from '../../../core/localization/language.js';
import { UiBytes, byteSize } from '../../../shared/presentation/ui-bytes.js';
import { StorageUsage } from './storage-usage.js';

const usage = (coversBytes: number, chaptersBytes: number, thumbnailsBytes = 0): Usage => ({
  coversBytes,
  thumbnailsBytes,
  chaptersBytes,
  totalBytes: coversBytes + thumbnailsBytes + chaptersBytes,
});

const conflict = (body: object) => new HttpErrorResponse({ status: 409, error: body });

function setup(api: Partial<Record<keyof StorageApi, unknown>>) {
  const injector = Injector.create({
    providers: [StorageUsage, { provide: StorageApi, useValue: api }],
  });

  return { injector, storage: injector.get(StorageUsage) };
}

describe('storage usage', () => {
  it('shows measured figures, hides them on failure and recovers on retry', async () => {
    const { injector, storage } = setup({
      usage: vi
        .fn()
        .mockResolvedValueOnce(usage(10, 20))
        .mockRejectedValueOnce(conflict({ code: 'STORAGE_UNAVAILABLE' }))
        .mockResolvedValueOnce(usage(0, 0)),
    });

    try {
      await storage.load();
      expect(storage.usage()).toEqual(usage(10, 20));
      await storage.load();
      expect(storage.usage()).toBeNull();
      expect(storage.loadError()).toBe('storage.errors.STORAGE_UNAVAILABLE');
      await storage.load();
      expect(storage.usage()).toEqual(usage(0, 0));
      expect(storage.loadError()).toBe('');
      expect(storage.loading()).toBe(false);
    } finally {
      injector.destroy();
    }
  });

  it('ignores a late measurement of a superseded load', async () => {
    const pending: ((value: Usage) => void)[] = [];
    const { injector, storage } = setup({
      usage: vi.fn(() => new Promise<Usage>((resolve) => pending.push(resolve))),
    });

    try {
      const first = storage.load();
      const second = storage.load();

      pending[1]!(usage(1, 1));
      await second;
      pending[0]!(usage(9, 9));
      await first;
      expect(storage.usage()).toEqual(usage(1, 1));
    } finally {
      injector.destroy();
    }
  });

  it('runs one deletion at a time, reports what it freed and measures again', async () => {
    let release: (value: StorageCleanup) => void = () => {};
    const api = {
      usage: vi.fn(async () => usage(0, 50)),
      deleteCovers: vi.fn(() => new Promise<StorageCleanup>((resolve) => (release = resolve))),
      deleteChapters: vi.fn(),
    };
    const { injector, storage } = setup(api);

    try {
      const running = storage.delete('covers');

      expect(storage.running()).toBe('covers');
      expect(await storage.delete('chapters')).toBe(false);
      expect(api.deleteChapters).not.toHaveBeenCalled();
      release({ freedBytes: 2048 });
      expect(await running).toBe(true);
      expect(storage.running()).toBeNull();
      expect(storage.result()).toEqual({ kind: 'covers', freedBytes: 2048, removed: 0, failed: 0 });
      expect(storage.error()).toBe('');
      expect(api.usage).toHaveBeenCalledTimes(1);
      expect(storage.usage()).toEqual(usage(0, 50));
    } finally {
      injector.destroy();
    }
  });

  it('deletes every chapter thumbnail alone, blocking the other deletions meanwhile', async () => {
    let release: (value: StorageCleanup) => void = () => {};
    const api = {
      usage: vi.fn(async () => usage(30, 50, 0)),
      deleteThumbnails: vi.fn(() => new Promise<StorageCleanup>((resolve) => (release = resolve))),
      deleteCovers: vi.fn(),
      deleteChapters: vi.fn(),
    };
    const { injector, storage } = setup(api);

    try {
      const running = storage.delete('thumbnails');

      expect(storage.running()).toBe('thumbnails');
      expect(await storage.delete('covers')).toBe(false);
      expect(await storage.delete('chapters')).toBe(false);
      release({ freedBytes: 4096 });
      expect(await running).toBe(true);
      expect(api.deleteCovers).not.toHaveBeenCalled();
      expect(api.deleteChapters).not.toHaveBeenCalled();
      expect(storage.result()).toEqual({ kind: 'thumbnails', freedBytes: 4096, removed: 0, failed: 0 });
      expect(storage.usage()).toEqual(usage(30, 50, 0));
    } finally {
      injector.destroy();
    }
  });

  it('names the thumbnail line and its action in both languages', () => {
    for (const catalog of [english, portuguese] as Record<string, string>[]) {
      for (const key of ['label', 'action', 'running', 'done', 'confirmTitle', 'consequence', 'confirm']) {
        expect(catalog[`storage.thumbnails.${key}`], key).toBeTruthy();
      }
    }

    expect((portuguese as Record<string, string>)['storage.thumbnails.label']).toBe('Miniaturas de capítulos');
    expect((portuguese as Record<string, string>)['storage.thumbnails.action']).toBe('Deletar todas as miniaturas');
  });

  it('keeps the counts of a partial chapter deletion as a recoverable error and refreshes usage', async () => {
    const api = {
      usage: vi.fn(async () => usage(0, 10)),
      deleteChapters: vi
        .fn()
        .mockRejectedValueOnce(conflict({ code: 'STORAGE_PARTIAL_CLEANUP', freedBytes: 100, removed: 2, failed: 1 }))
        .mockRejectedValueOnce(conflict({ code: 'STORAGE_OPERATION_IN_PROGRESS' }))
        .mockResolvedValueOnce({ freedBytes: 10, removed: 1, failed: 0 }),
    };
    const { injector, storage } = setup(api);

    try {
      await storage.delete('chapters');
      expect(storage.error()).toBe('storage.errors.STORAGE_PARTIAL_CLEANUP');
      expect(storage.result()).toEqual({
        kind: 'chapters',
        freedBytes: 100,
        removed: 2,
        failed: 1,
      });
      expect(storage.usage()).toEqual(usage(0, 10));
      await storage.delete('chapters');
      expect(storage.error()).toBe('storage.errors.STORAGE_OPERATION_IN_PROGRESS');
      expect(storage.result()).toBeNull();
      await storage.delete('chapters');
      expect(storage.error()).toBe('');
      expect(storage.result()).toEqual({ kind: 'chapters', freedBytes: 10, removed: 1, failed: 0 });
      expect(api.usage).toHaveBeenCalledTimes(3);
    } finally {
      injector.destroy();
    }
  });

  it('publishes nothing after its owner is destroyed', async () => {
    let release: (value: Usage) => void = () => {};
    const { injector, storage } = setup({
      usage: vi.fn(() => new Promise<Usage>((resolve) => (release = resolve))),
    });
    const load = storage.load();

    injector.destroy();
    release(usage(5, 5));
    await load.catch(() => undefined);
    expect(storage.usage()).toBeNull();
    expect(await storage.delete('covers')).toBe(false);
  });
});

describe('byte sizes', () => {
  it('uses binary units in the interface locale and translated unit names', () => {
    expect(byteSize(0, 'en-US')).toEqual({ value: '0', unit: 'B' });
    expect(byteSize(1023, 'en-US')).toEqual({ value: '1,023', unit: 'B' });
    expect(byteSize(1536, 'en-US')).toEqual({ value: '1.5', unit: 'KB' });
    expect(byteSize(1536, 'pt-BR')).toEqual({ value: '1,5', unit: 'KB' });
    expect(byteSize(5 * 1024 ** 3, 'pt-BR')).toEqual({ value: '5', unit: 'GB' });
    expect(byteSize(-1, 'en-US')).toEqual({ value: '0', unit: 'B' });

    let locale = 'en-US';
    const injector = Injector.create({
      providers: [UiBytes, provideTranslateService({ fallbackLang: 'en-us' }), { provide: Language, useValue: { locale: () => locale } }],
    });
    const translate = injector.get(TranslateService);

    translate.setTranslation('en-us', english);
    translate.setTranslation('pt-br', portuguese);
    translate.use('en-us');
    const bytes = injector.get(UiBytes);

    expect(bytes.transform(3 * 1024 ** 2)).toBe('3 MB');
    locale = 'pt-BR';
    translate.use('pt-br');
    expect(bytes.transform(1.25 * 1024 ** 2)).toBe('1,3 MB');
    injector.destroy();
  });
});
