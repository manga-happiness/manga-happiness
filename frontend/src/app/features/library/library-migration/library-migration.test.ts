import '@angular/compiler';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { expect, it, vi } from 'vitest';
import { CatalogApi } from '../../../core/api/catalog-api.js';
import type { Details, Manga, WorkMetadata } from '../../../core/api/catalog.models.js';
import { LibraryApi } from '../../../core/api/library-api.js';
import { LibraryEntries } from '../../../core/library/library-entries.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { LibraryMigration } from './library-migration.js';

interface Option {
  id: 'title' | 'cover' | 'description';
  checked: boolean;
  disabled?: boolean;
  help: string;
  reason: string | null;
  warning: string | null;
}

/** The protected members the template uses, reached for the test. */
interface Dialog {
  choices(): Option[];
  chapters(): number | null;
  target(): Manga | null;
  choose(manga: Manga): void;
  setChoice(id: Option['id'], event: Event): void;
  confirm(): Promise<void>;
}

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

function setInput(target: unknown, value: unknown) {
  const node = (target as Record<symbol, InputNode>)[SIGNAL]!;

  node.applyValueToInputSignal(node, value);
}

const metadata = (patch: Partial<WorkMetadata> = {}): WorkMetadata => ({
  revision: 1,
  sourceTitle: 'Current',
  sourceDescription: null,
  titleChosen: false,
  descriptionChosen: false,
  coverStored: true,
  coverChosen: false,
  ...patch,
});
const result = { sourceId: 'pt.b', id: 'b', title: 'Found', coverUrl: null, description: null, genres: [], url: null } as Manga;

async function open(work: WorkMetadata, target: Partial<Manga> = { coverUrl: 'cover', description: 'New text' }) {
  const confirmMigration = vi.fn(async () => ({}) as Details);
  const injector = Injector.create({
    providers: [
      { provide: LibraryApi, useValue: { confirmMigration, migrationTargets: async () => [] } },
      {
        provide: CatalogApi,
        useValue: { details: async () => ({ manga: { ...result, title: 'Found at the source', ...target }, chapters: [{}, {}] }) },
      },
      { provide: LibraryEntries, useValue: { reload: async () => {} } },
      { provide: RuntimeStatus, useValue: { refresh: async () => {} } },
      { provide: SourceAvailability, useValue: { managementReady: signal(true), sourceName: (id: string) => id } },
    ],
  });
  const component = runInInjectionContext(injector, () => new LibraryMigration());

  setInput(component.data, {
    manga: { libraryId: 'mh-1', bindingRevision: 4, sourceId: 'pt.a', id: 'a', title: 'Current', description: 'Old text' },
    chapters: [],
    metadata: work,
  });
  const dialog = component as unknown as Dialog;

  dialog.choose(result);
  await vi.waitFor(() => expect(dialog.chapters()).toBe(2));

  return { dialog, confirmMigration, injector };
}

const uncheck = { target: { checked: false } } as unknown as Event;
const checked = (dialog: Dialog) => Object.fromEntries(dialog.choices().map((option) => [option.id, option.checked]));

it('takes the name, the cover and the description of the new source by default', async () => {
  const { dialog, confirmMigration, injector } = await open(metadata());

  expect(checked(dialog)).toEqual({ title: true, cover: true, description: true });
  expect(dialog.choices().every((option) => option.reason === null && option.warning === null)).toBe(true);
  expect(dialog.target()?.title).toBe('Found at the source');
  await dialog.confirm();
  expect(confirmMigration).toHaveBeenCalledWith('mh-1', 4, 'pt.b', 'b', {
    keepDownloads: true,
    useSourceTitle: true,
    useSourceCover: true,
    useSourceDescription: true,
  });
  injector.destroy();
});

it('starts unchecked, and says why, for what a person chose', async () => {
  const { dialog, confirmMigration, injector } = await open(metadata({ titleChosen: true, coverChosen: true }));

  expect(checked(dialog)).toEqual({ title: false, cover: false, description: true });
  expect(dialog.choices().map((option) => option.reason)).toEqual(['migration.chosenByPerson', 'migration.chosenByPerson', null]);
  dialog.setChoice('description', uncheck);
  await dialog.confirm();
  expect(confirmMigration).toHaveBeenCalledWith('mh-1', 4, 'pt.b', 'b', {
    keepDownloads: true,
    useSourceTitle: false,
    useSourceCover: false,
    useSourceDescription: false,
  });
  injector.destroy();
});

it('warns about what the new source does not give, only while it would be used', async () => {
  const { dialog, injector } = await open(metadata(), { coverUrl: null, description: null });

  expect(dialog.choices().map((option) => option.warning)).toEqual([null, 'migration.noSourceCover', 'migration.noSourceDescription']);
  dialog.setChoice('description', uncheck);
  expect(dialog.choices()[2]).toMatchObject({ warning: null, help: 'migration.useSourceDescriptionOff' });
  injector.destroy();
});

it('cannot keep a cover the work does not have', async () => {
  const { dialog, injector } = await open(metadata({ coverStored: false }));

  expect(dialog.choices()[1]).toMatchObject({ checked: true, disabled: true, reason: 'migration.noStoredCover' });
  injector.destroy();
});
