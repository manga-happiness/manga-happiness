import { describe, expect, it } from 'vitest';
import { initialMihonSource } from './mihon-source-selection.js';

const yomu = { id: 'pt.yomumangas', name: 'Yomu Mangás' };
const toon = { id: 'pt.toonlivre', name: 'ToonLivre' };
const available = [yomu, toon];

describe('initialMihonSource', () => {
  it('prefers the resolved original source even when it is later in the list or renamed', () => {
    expect(initialMihonSource(available, { sourceId: toon.id, name: 'Manga Livre' })).toBe(toon.id);
  });

  it('uses a unique installed name when the backup source ID is unknown', () => {
    expect(initialMihonSource(available, { sourceId: null, name: toon.name })).toBe(toon.id);
  });

  it('defaults to the first installed source when the name is unavailable or ambiguous', () => {
    const duplicateName = { id: 'pt.other', name: toon.name };

    expect(initialMihonSource(available, { sourceId: null, name: 'Missing' })).toBe(yomu.id);
    expect(initialMihonSource([...available, duplicateName], { sourceId: null, name: toon.name })).toBe(yomu.id);
    expect(initialMihonSource([], undefined)).toBe('');
  });

  it('prefers the original in a personal review and otherwise searches the whole server library', () => {
    expect(initialMihonSource(available, { sourceId: toon.id, name: 'Manga Livre' }, true)).toBe(toon.id);
    expect(initialMihonSource(available, { sourceId: null, name: toon.name }, true)).toBe(toon.id);
    expect(initialMihonSource(available, { sourceId: null, name: 'Missing' }, true)).toBe('');
    expect(initialMihonSource(available, undefined, true)).toBe('');
  });

  it('only considers the sources that claim an ambiguous upstream ID in a personal review', () => {
    const unrelated = { id: 'pt.unrelated', name: toon.name };
    const availableWithUnrelated = [...available, unrelated];

    expect(initialMihonSource(availableWithUnrelated, { sourceId: null, name: toon.name, candidates: [yomu.id, toon.id] }, true)).toBe(
      toon.id,
    );
    expect(initialMihonSource(availableWithUnrelated, { sourceId: null, name: toon.name, candidates: [yomu.id] }, true)).toBe('');
  });
});
