import { expect, it } from 'vitest';
import type { Details } from '../../../core/api/catalog.models.js';
import { changed, draftOf, editOf, withTitle } from './work-editor-draft.js';

const details = (patch: Partial<NonNullable<Details['metadata']>> = {}) =>
  ({
    manga: { title: 'Solo Leveling', description: null },
    chapters: [],
    alternativeTitles: ['Ore dake'],
    metadata: { revision: 3, sourceTitle: 'Ore dake', titleChosen: true, descriptionChosen: false, ...patch },
  }) as unknown as Details;

it('sends only what the person chose and lets the rest follow the source', () => {
  const draft = draftOf(details());

  expect(draft).toEqual({ title: 'Solo Leveling', followTitle: false, description: '', followDescription: true, titles: ['Ore dake'] });
  expect(editOf(draft, 3)).toEqual({ revision: 3, title: 'Solo Leveling', description: null, alternativeTitles: ['Ore dake'] });
  // An empty description of the person's own means the work has none.
  expect(editOf({ ...draft, title: ' Name ', followDescription: false }, 3)).toMatchObject({ title: 'Name', description: '' });
  expect(editOf({ ...draft, followTitle: true }, 3).title).toBeNull();
});

it('refuses a blank name and one the work already has', () => {
  const draft = draftOf(details());

  expect(withTitle(draft, '  ')).toBe('workEditor.nameRequired');
  expect(withTitle(draft, 'ORE DAKE')).toBe('workEditor.nameExists');
  expect(withTitle(draft, 'solo leveling')).toBe('workEditor.nameExists');
  expect(withTitle(draft, ' Na Honjaman ')).toMatchObject({ titles: ['Ore dake', 'Na Honjaman'] });
});

it('knows when there is something to lose', () => {
  const draft = draftOf(details());

  expect(changed(draft, draftOf(details()))).toBe(false);
  expect(changed(draft, { ...draft, titles: [] })).toBe(true);
});
