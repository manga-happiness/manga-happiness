import { expect, it } from 'vitest';
import type { WorkMetadata } from '../../../core/api/catalog.models.js';
import { initialChoices, keepableCover } from './migration-choices.js';

const metadata = (patch: Partial<WorkMetadata> = {}): WorkMetadata => ({
  revision: 1,
  sourceTitle: 'Source',
  sourceDescription: null,
  titleChosen: false,
  descriptionChosen: false,
  coverStored: true,
  coverChosen: false,
  ...patch,
});

it('takes everything from the new source for a work nobody edited', () => {
  expect(initialChoices(metadata())).toEqual({ title: true, cover: true, description: true });
  expect(initialChoices(undefined)).toEqual({ title: true, cover: true, description: true });
});

it('keeps only what a person chose', () => {
  expect(initialChoices(metadata({ titleChosen: true, coverChosen: true }))).toEqual({ title: false, cover: false, description: true });
  expect(initialChoices(metadata({ descriptionChosen: true }))).toEqual({ title: true, cover: true, description: false });
});

it('has no cover to keep before one is stored', () => {
  expect(keepableCover(metadata({ coverStored: false }))).toBe(false);
  expect(initialChoices(metadata({ coverStored: false, coverChosen: true })).cover).toBe(true);
});
