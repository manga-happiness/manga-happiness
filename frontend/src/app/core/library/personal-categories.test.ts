import '@angular/compiler';
import { Injector } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { CategoriesApi } from '../api/categories-api.js';
import type { Category } from '../api/categories.models.js';
import { AuthSession } from '../auth/auth-session.js';
import { fakeAuthSession } from '../auth/auth-session.fake.js';
import { PersonalCategories } from './personal-categories.js';

it('keeps a delayed category write out of the next session', async () => {
  const auth = fakeAuthSession('reader');
  const created = Promise.withResolvers<Category>();
  const next = { id: 'next', name: 'Next category' };
  const create = vi.fn(() => created.promise);
  const list = vi.fn(async () => [next]);
  const injector = Injector.create({
    providers: [PersonalCategories, { provide: AuthSession, useValue: auth }, { provide: CategoriesApi, useValue: { create, list } }],
  });
  const directory = injector.get(PersonalCategories);
  const pending = directory.create('Private');

  expect(create).toHaveBeenCalledWith('Private', true);
  auth.endSession();
  auth.setRole('reader');
  await directory.reload();
  created.resolve({ id: 'prior', name: 'Private' });
  await pending;

  expect(list).toHaveBeenCalledWith(true);
  expect(directory.categories()).toEqual([next]);
});
