import '@angular/compiler';
import { Injector } from '@angular/core';
import { describe, expect, it, vi } from 'vitest';
import { CatalogApi } from '../api/catalog-api.js';
import type { Source } from '../api/catalog.models.js';
import { SourceManagementApi } from '../api/source-management-api.js';
import type { SourceInstallation, SourceRepository } from '../api/source-management.models.js';
import { LibraryEntries } from '../library/library-entries.js';
import { fakeAuthProvider } from '../auth/auth-session.fake.js';
import { SourceAvailability } from './source-availability.js';

function setup(management: Partial<Record<keyof SourceManagementApi, unknown>>, sources = {}) {
  const injector = Injector.create({
    providers: [
      SourceAvailability,
      fakeAuthProvider(),
      { provide: SourceManagementApi, useValue: management },
      { provide: CatalogApi, useValue: sources },
      { provide: LibraryEntries, useValue: { reload: async () => [] } },
    ],
  });

  return { injector, availability: injector.get(SourceAvailability) };
}

describe('sources confirmed by durable installations', () => {
  it('rejects advertised sources until a matching READY installation revision exists', async () => {
    let advertised: Source[] = ['pt.mangaflix', 'pt.toonlivre'].map((id) => ({
      id,
      name: id,
      version: '1.0.0',
      language: 'pt-br',
      capabilities: {},
    }));
    let installed: SourceInstallation[] = [];
    const { injector, availability } = setup(
      {
        repositories: async () => [],
        installations: async () => installed,
        operations: async () => [],
        catalog: async () => [],
      },
      { sources: async () => advertised },
    );

    try {
      await availability.reloadSources();
      await availability.reloadSourceManagement();
      expect(availability.sources()).toEqual([]);
      installed = [{ sourceId: 'pt.toonlivre', revision: 'a', status: 'READY' } as SourceInstallation];
      await availability.reloadSourceManagement();
      expect(availability.sources()).toEqual([]);
      advertised = advertised.map((source) => ({ ...source, sourceRevision: 'a' }));
      await availability.reloadSources();
      expect(availability.sources().map((source) => source.id)).toEqual(['pt.toonlivre']);
      installed = [{ ...installed[0]!, revision: 'b' }];
      await availability.reloadSourceManagement();
      expect(availability.sources()).toEqual([]);
    } finally {
      injector.destroy();
    }
  });

  it('counts installed sources with a newer offered version', async () => {
    const offer = { sourceId: 'pt.toonlivre' };
    const installed = [
      { sourceId: 'pt.toonlivre', revision: 'a', status: 'READY', updates: [offer] },
      { sourceId: 'pt.mangaflix', revision: 'b', status: 'READY', updates: [] },
      { sourceId: 'en.mangaplus', revision: 'c', status: 'PENDING', updates: [offer, offer] },
    ] as unknown as SourceInstallation[];
    const { injector, availability } = setup({
      repositories: async () => [],
      installations: async () => installed,
      operations: async () => [],
      catalog: async () => [],
    });

    try {
      expect(availability.pendingUpdates()).toBe(0);
      await availability.reloadSourceManagement();
      expect(availability.pendingUpdates()).toBe(2);
    } finally {
      injector.destroy();
    }
  });

  it('lists READY and PENDING installations as unavailable while the runner cannot answer', async () => {
    let runnerOnline = false;
    const installed = [
      { sourceId: 'pt.toonlivre', name: 'ToonLivre', revision: 'a', status: 'READY' },
      { sourceId: 'pt.mangaflix', name: 'MangaFlix', revision: 'b', status: 'PENDING' },
      { sourceId: 'pt.broken', name: 'Broken', revision: 'c', status: 'INCOMPATIBLE' },
    ] as SourceInstallation[];
    const { injector, availability } = setup(
      {
        repositories: async () => [],
        installations: async () => installed,
        operations: async () => [],
        catalog: async () => [],
      },
      {
        sources: async () => {
          if (!runnerOnline) {
            throw new Error('runner offline');
          }

          return [
            {
              id: 'pt.toonlivre',
              name: 'ToonLivre',
              version: '1.0.0',
              language: 'pt-br',
              capabilities: {},
              sourceRevision: 'a',
            },
          ] satisfies Source[];
        },
      },
    );

    try {
      await availability.reloadSourceManagement();
      expect(availability.sourcesError()).not.toBe('');
      expect(availability.sources()).toEqual([]);
      expect(availability.listedSources()).toEqual([
        { id: 'pt.mangaflix', name: 'MangaFlix', available: false },
        { id: 'pt.toonlivre', name: 'ToonLivre', available: false },
      ]);
      expect(availability.someSourcesUnavailable()).toBe(true);
      runnerOnline = true;
      await availability.reloadSources();
      expect(availability.sourcesError()).toBe('');
      expect(availability.listedSources()).toEqual([
        { id: 'pt.mangaflix', name: 'MangaFlix', available: false },
        { id: 'pt.toonlivre', name: 'ToonLivre', available: true },
      ]);
      expect(availability.someSourcesUnavailable()).toBe(true);
    } finally {
      injector.destroy();
    }
  });

  it('reports installed sources without any repository', async () => {
    let installed = [{ sourceId: 'pt.broken', name: 'Broken', revision: 'c', status: 'INCOMPATIBLE' }] as SourceInstallation[];
    const { injector, availability } = setup(
      {
        repositories: async () => [],
        installations: async () => installed,
        operations: async () => [],
        catalog: async () => [],
      },
      { sources: async () => [] },
    );

    try {
      expect(availability.hasInstallations()).toBe(false);
      await availability.reloadSourceManagement();
      expect(availability.hasRepositories()).toBe(false);
      expect(availability.hasInstallations()).toBe(false);
      installed = [...installed, { sourceId: 'pt.toonlivre', name: 'ToonLivre', revision: 'a', status: 'READY' } as SourceInstallation];
      await availability.reloadSourceManagement();
      expect(availability.hasRepositories()).toBe(false);
      expect(availability.hasInstallations()).toBe(true);
    } finally {
      injector.destroy();
    }
  });

  it('keeps the newest repository answer and does not treat a failure as an empty list', async () => {
    const replies: Array<(value: SourceRepository[]) => void> = [];
    let fail = false;
    const { injector, availability } = setup({
      repositories: async () => {
        if (fail) {
          throw new Error('unavailable');
        }

        return new Promise<SourceRepository[]>((resolve) => replies.push(resolve));
      },
    });

    try {
      const old = availability.reloadRepositories();
      const current = availability.reloadRepositories();

      replies[1]!([{ id: 'peer' } as SourceRepository]);
      await current;
      replies[0]!([]);
      await old;
      expect(availability.repositories().map((repository) => repository.id)).toEqual(['peer']);
      fail = true;
      await expect(availability.reloadRepositories()).rejects.toThrow();
      expect(availability.hasRepositories()).toBe(true);
      expect(availability.repositoriesError()).not.toBe('');
    } finally {
      injector.destroy();
    }
  });

  it('coalesces invalidations without losing one received during an older request', async () => {
    let reply!: (value: SourceInstallation[]) => void;
    const installations = vi
      .fn(async () => [] as SourceInstallation[])
      .mockImplementationOnce(() => new Promise((resolve) => (reply = resolve)));
    const { injector, availability } = setup({
      repositories: async () => [],
      installations,
      operations: async () => [],
      catalog: async () => [],
    });

    try {
      const first = availability.reloadSourceManagement();

      for (let i = 0; i < 20; i++) {
        expect(availability.reloadSourceManagement()).toBe(first);
      }

      reply([]);
      await first;
      expect(installations).toHaveBeenCalledTimes(2);
      expect(availability.managementReady()).toBe(true);
      // A failure is reported once, without automatic retries; the next invalidation recovers.
      installations.mockRejectedValueOnce(new Error('offline'));
      await availability.reloadSourceManagement();
      expect(availability.managementError()).not.toBe('');
      expect(installations).toHaveBeenCalledTimes(3);
      await availability.reloadSourceManagement();
      expect(availability.managementError()).toBe('');
    } finally {
      injector.destroy();
    }
  });
});
