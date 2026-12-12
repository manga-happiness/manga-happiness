import '@angular/compiler';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { PersonalLibraryApi } from '../../../core/api/personal-library-api.js';
import { PersonalCategories } from '../../../core/library/personal-categories.js';
import { PAGE_FORM_PAGES, PAGE_FORM_SAVE, PageForm } from '../../../shared/ui/page-form.js';
import { PersonalLibrarySettings } from './personal-library-settings.js';

/** The protected members the template uses, reached for the test. */
interface Section {
  autoAdd(): boolean | null;
  defaults(): readonly string[] | null;
  loaded(): boolean;
  setAutoAdd(value: boolean): void;
  selectDefaults(categoryIds: readonly string[]): void;
}

async function open(write: (page: string, body: object) => Promise<unknown>) {
  const api = {
    preferences: vi.fn(async () => ({ autoAdd: false })),
    defaultCategories: vi.fn(async () => ({ categoryIds: ['reading'] })),
  };
  const categories = {
    categories: signal([
      { id: 'later', name: 'Depois' },
      { id: 'reading', name: 'Lendo' },
    ]),
    reload: vi.fn(async () => []),
  };
  const injector = Injector.create({
    providers: [
      PageForm,
      { provide: PAGE_FORM_PAGES, useValue: new Set(['library']) },
      { provide: PAGE_FORM_SAVE, useValue: write },
      { provide: PersonalLibraryApi, useValue: api },
      { provide: PersonalCategories, useValue: categories },
    ],
  });
  const section = runInInjectionContext(injector, () => new PersonalLibrarySettings()) as unknown as Section;

  await vi.waitFor(() => expect(section.loaded()).toBe(true));

  return { categories, section, form: injector.get(PageForm), destroy: () => (injector as unknown as { destroy(): void }).destroy() };
}

it('keeps automatic inclusion and the default categories as one draft saved by the page', async () => {
  const write = vi.fn(async (_page: string, body: object) => body);
  const { categories, section, form, destroy } = await open(write);

  expect(categories.reload).toHaveBeenCalled();
  section.setAutoAdd(true);
  section.selectDefaults(['reading', 'later']);
  expect(write).not.toHaveBeenCalled();
  await form.save('library');
  expect(write).toHaveBeenCalledExactlyOnceWith('library', { autoAdd: true, defaultCategoryIds: ['reading', 'later'] });
  expect(section.autoAdd()).toBe(true);
  expect(section.defaults()).toEqual(['reading', 'later']);
  destroy();
});

it('keeps the draft when the server refuses the page', async () => {
  const { section, form, destroy } = await open(async () => {
    throw new Error('refused');
  });

  section.selectDefaults([]);
  await form.save('library');
  expect(section.defaults()).toEqual([]);
  expect(form.outcome()?.error).not.toBe('');
  destroy();
});
