import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector, runInInjectionContext } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { expect, it, vi } from 'vitest';
import { LibraryApi } from '../../../core/api/library-api.js';
import type { Details, WorkMetadataEdit } from '../../../core/api/catalog.models.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { WorkEditor } from './work-editor.js';
import type { WorkDraft } from './work-editor-draft.js';

/** The protected members the template uses, reached for the test. */
interface Editor {
  draft(): WorkDraft;
  added(): string;
  addError(): string;
  error(): string;
  conflict(): boolean;
  saving(): boolean;
  sourceTitle(): string | null;
  titleMissing(): boolean;
  edit(patch: Partial<WorkDraft>): void;
  followTitle(): void;
  followDescription(): void;
  typeAdded(value: string): void;
  add(): boolean;
  addByKeyboard(event: Event): void;
  remove(title: string): void;
  save(): Promise<void>;
  reload(): Promise<void>;
  visible(): boolean;
  visibleChanged(visible: boolean): Promise<void>;
  close(): Promise<boolean>;
}

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

function setInput(target: unknown, value: unknown) {
  const node = (target as Record<symbol, InputNode>)[SIGNAL]!;

  node.applyValueToInputSignal(node, value);
}

const work = (title: string, revision: number, titles: string[] = []) =>
  ({
    manga: { libraryId: 'mh-1', sourceId: 'pt.a', librarySourceId: 'pt.a', title, description: 'Text' },
    chapters: [],
    alternativeTitles: titles,
    metadata: { revision, sourceTitle: 'Ore dake', sourceDescription: 'Source text', titleChosen: false, descriptionChosen: false },
  }) as unknown as Details;

function open(api: Partial<Record<'editMetadata' | 'resolve', unknown>>, accept = true) {
  const ask = vi.fn(async () => accept);
  const injector = Injector.create({
    providers: [
      { provide: LibraryApi, useValue: api },
      { provide: Confirmation, useValue: { ask } },
    ],
  });
  const component = runInInjectionContext(injector, () => new WorkEditor());
  const saved = vi.fn();
  const cancelled = vi.fn();

  setInput(component.data, work('Ore dake', 1, ['Other']));
  component.saved.subscribe(saved);
  component.cancelled.subscribe(cancelled);
  component.ngOnInit();

  return { editor: component as unknown as Editor, saved, cancelled, ask, injector };
}

it('saves the name, the description and the names in one request, with a name still being typed', async () => {
  const editMetadata = vi.fn<(id: string, edit: WorkMetadataEdit) => Promise<Details>>(async () => work('Solo Leveling', 2));
  const { editor, saved, injector } = open({ editMetadata });

  editor.edit({ title: 'Solo Leveling', followTitle: false });
  expect(editor.sourceTitle()).toBe('Ore dake');
  editor.remove('Other');
  editor.typeAdded(' Na Honjaman ');
  await editor.save();
  expect(editMetadata).toHaveBeenCalledExactlyOnceWith('mh-1', {
    revision: 1,
    title: 'Solo Leveling',
    description: null,
    alternativeTitles: ['Na Honjaman'],
  });
  expect(saved).toHaveBeenCalledOnce();
  injector.destroy();
});

it('returns each field to the source on its own', async () => {
  const editMetadata = vi.fn(async () => work('Ore dake', 2));
  const { editor, injector } = open({ editMetadata });

  editor.edit({ title: 'Mine', followTitle: false, description: '', followDescription: false });
  editor.followTitle();
  expect(editor.draft()).toMatchObject({ title: 'Ore dake', followTitle: true, description: '', followDescription: false });
  expect(editor.sourceTitle()).toBeNull();
  editor.followDescription();
  expect(editor.draft().description).toBe('Source text');
  await editor.save();
  expect(editMetadata).toHaveBeenCalledWith('mh-1', { revision: 1, title: null, description: null, alternativeTitles: ['Other'] });
  injector.destroy();
});

it('warns about a repeated or blank name and never saves a work without one', async () => {
  const editMetadata = vi.fn();
  const { editor, injector } = open({ editMetadata });
  const enter = { preventDefault: vi.fn() } as unknown as Event;

  editor.typeAdded('OTHER');
  editor.addByKeyboard(enter);
  expect(enter.preventDefault).toHaveBeenCalled();
  expect(editor.addError()).toBe('workEditor.nameExists');
  await editor.save();
  editor.typeAdded('');
  expect(editor.addError()).toBe('');
  editor.edit({ title: '   ', followTitle: false });
  expect(editor.titleMissing()).toBe(true);
  await editor.save();
  expect(editMetadata).not.toHaveBeenCalled();
  injector.destroy();
});

it('keeps what was typed after a conflict until the person loads the current values', async () => {
  const conflict = new HttpErrorResponse({ status: 409, error: { code: 'STALE_WORK_METADATA' } });
  const editMetadata = vi.fn(async (): Promise<Details> => {
    throw conflict;
  });
  const resolve = vi.fn(async () => work('Ana', 5));
  const { editor, saved, injector } = open({ editMetadata, resolve });

  editor.edit({ title: 'Bia', followTitle: false });
  await editor.save();
  expect(saved).not.toHaveBeenCalled();
  expect(editor.conflict()).toBe(true);
  expect(editor.error()).toBe('workEditor.errors.STALE_WORK_METADATA');
  expect(editor.draft().title).toBe('Bia');
  await editor.reload();
  expect(resolve).toHaveBeenCalledWith('pt.a', 'mh-1');
  expect(editor.draft().title).toBe('Ana');
  expect(editor.conflict()).toBe(false);
  editMetadata.mockResolvedValueOnce(work('Ana', 6));
  await editor.save();
  expect(editMetadata).toHaveBeenLastCalledWith('mh-1', expect.objectContaining({ revision: 5 }));
  injector.destroy();
});

it('asks before losing changes and closes at once without any', async () => {
  const untouched = open({});

  await untouched.editor.close();
  expect(untouched.ask).not.toHaveBeenCalled();
  expect(untouched.cancelled).toHaveBeenCalledOnce();
  untouched.injector.destroy();
  const refused = open({}, false);

  refused.editor.edit({ title: 'Mine', followTitle: false });
  await refused.editor.close();
  expect(refused.ask).toHaveBeenCalledOnce();
  expect(refused.cancelled).not.toHaveBeenCalled();
  // Escape hides the dialog by itself: keeping the edit shows it again with what was typed.
  await refused.editor.visibleChanged(false);
  expect(refused.editor.visible()).toBe(true);
  expect(refused.editor.draft().title).toBe('Mine');
  refused.injector.destroy();
});
