import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector, runInInjectionContext } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { LibraryApi } from '../../../core/api/library-api.js';
import { CoverUpload, MAX_COVER_BYTES } from './cover-upload.js';

/** The protected members the template uses, reached for the test. */
interface Dialog {
  file(): File | null;
  preview(): string | null;
  error(): string;
  sending(): boolean;
  take(file: File | null): void;
  unreadable(): void;
  send(): Promise<void>;
}

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

function setInput(target: unknown, value: unknown) {
  const node = (target as Record<symbol, InputNode>)[SIGNAL]!;

  node.applyValueToInputSignal(node, value);
}

let released: string[] = [];

beforeEach(() => {
  let count = 0;

  released = [];
  vi.spyOn(URL, 'createObjectURL').mockImplementation(() => `blob:${++count}`);
  vi.spyOn(URL, 'revokeObjectURL').mockImplementation((url) => void released.push(url));
});

afterEach(() => vi.restoreAllMocks());

function open(uploadCover: (id: string, file: Blob) => Promise<{ coverUrl: string }>) {
  const injector = Injector.create({ providers: [{ provide: LibraryApi, useValue: { uploadCover } }] });
  const component = runInInjectionContext(injector, () => new CoverUpload());
  const saved = vi.fn();

  setInput(component.libraryId, 'mh-1');
  component.saved.subscribe(saved);

  return { dialog: component as unknown as Dialog, saved, injector };
}

const image = (size = 3) => new File([new Uint8Array(size)], 'cover.png', { type: 'image/png' });

it('shows the image before sending it and answers its new address', async () => {
  const uploadCover = vi.fn(async () => ({ coverUrl: 'api/library/entries/mh-1/cover?v=new' }));
  const { dialog, saved, injector } = open(uploadCover);

  await dialog.send();
  expect(uploadCover).not.toHaveBeenCalled();
  dialog.take(image());
  expect(dialog.preview()).toBe('blob:1');
  const other = image();

  dialog.take(other);
  expect(released).toEqual(['blob:1']);
  await dialog.send();
  expect(uploadCover).toHaveBeenCalledExactlyOnceWith('mh-1', other);
  expect(saved).toHaveBeenCalledWith('api/library/entries/mh-1/cover?v=new');
  injector.destroy();
});

it('refuses a large file and one that is not an image without sending them', () => {
  const uploadCover = vi.fn();
  const { dialog, injector } = open(uploadCover);

  dialog.take(image(MAX_COVER_BYTES + 1));
  expect(dialog.error()).toBe('coverUpload.errors.COVER_FILE_TOO_LARGE');
  expect(dialog.file()).toBeNull();
  dialog.take(image());
  expect(dialog.error()).toBe('');
  dialog.unreadable();
  expect(dialog.error()).toBe('coverUpload.errors.INVALID_COVER_FILE');
  expect(dialog.file()).toBeNull();
  injector.destroy();
});

it('keeps the chosen file after a failure so it can be sent again', async () => {
  const uploadCover = vi
    .fn<(id: string, file: Blob) => Promise<{ coverUrl: string }>>()
    .mockRejectedValueOnce(new HttpErrorResponse({ status: 400, error: { code: 'INVALID_COVER_FILE' } }))
    .mockResolvedValueOnce({ coverUrl: 'new' });
  const { dialog, saved, injector } = open(uploadCover);

  dialog.take(image());
  await dialog.send();
  expect(dialog.error()).toBe('coverUpload.errors.INVALID_COVER_FILE');
  expect(dialog.file()).not.toBeNull();
  expect(dialog.sending()).toBe(false);
  await dialog.send();
  expect(saved).toHaveBeenCalledExactlyOnceWith('new');
  injector.destroy();
});
