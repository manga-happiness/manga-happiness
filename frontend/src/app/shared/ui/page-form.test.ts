import '@angular/compiler';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { PAGE_FORM_PAGES, PAGE_FORM_SAVE, PageForm, registerPagePart } from './page-form.js';

function open(write: (page: string, body: object) => Promise<unknown>) {
  const injector = Injector.create({
    providers: [PageForm, { provide: PAGE_FORM_PAGES, useValue: new Set(['library']) }, { provide: PAGE_FORM_SAVE, useValue: write }],
  });
  const form = injector.get(PageForm);
  const part = (draft: () => object | null) => {
    const applied = vi.fn();

    runInInjectionContext(injector, () => registerPagePart(() => true, draft, applied));

    return applied;
  };

  return { form, part };
}

it('merges every part into one request and hands the answer back to each part', async () => {
  const write = vi.fn(async (_page: string, body: object) => ({ ...body, confirmed: true }));
  const { form, part } = open(write);
  const first = part(() => ({ categories: ['a'] }));
  const second = part(() => ({ nsfw: true }));

  await form.save('library');

  expect(write).toHaveBeenCalledExactlyOnceWith('library', { categories: ['a'], nsfw: true });
  expect(first).toHaveBeenCalledWith({ categories: ['a'], nsfw: true, confirmed: true });
  expect(second).toHaveBeenCalledWith({ categories: ['a'], nsfw: true, confirmed: true });
  expect(form.outcome()?.error).toBe('');
});

it('sends nothing while a part is invalid, for a page it does not save or while a save runs', async () => {
  let release!: () => void;
  const write = vi.fn(() => new Promise<unknown>((resolve) => (release = () => resolve({}))));
  const { form, part } = open(write);
  const valid = signal<object | null>(null);

  part(() => valid());
  await form.save('library');
  expect(form.outcome()?.error).toBe('common.saveInvalid');
  await form.save('runner');
  expect(write).not.toHaveBeenCalled();

  valid.set({ value: 1 });
  const saving = form.save('library');

  expect(form.busy()).toBe(true);
  await form.save('library');
  release();
  await saving;
  expect(write).toHaveBeenCalledOnce();
  expect(form.busy()).toBe(false);
});

it('keeps the drafts and reports the error when the server refuses them', async () => {
  const { form, part } = open(async () => {
    throw new Error('refused');
  });
  const draft = { value: 7 };
  const applied = part(() => draft);

  await form.save('library');

  expect(applied).not.toHaveBeenCalled();
  expect(form.outcome()?.error).not.toBe('');
  expect(form.busy()).toBe(false);
});
