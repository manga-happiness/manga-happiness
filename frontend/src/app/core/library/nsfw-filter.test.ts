import { describe, expect, it } from 'vitest';
import { withoutNsfw } from './nsfw-filter.js';

const works = [
  { id: 'a', nsfw: true },
  { id: 'b', nsfw: false },
  { id: 'c' as const, nsfw: undefined },
  { id: 'd', nsfw: true },
];
const nsfw = (work: { nsfw?: boolean }) => work.nsfw === true;

describe('withoutNsfw', () => {
  it('hides NSFW items only while the switch is on', () => {
    expect(withoutNsfw(works, true, nsfw).map((work) => work.id)).toEqual(['b', 'c']);
    expect(withoutNsfw(works, false, nsfw).map((work) => work.id)).toEqual(['a', 'b', 'c', 'd']);
  });

  it('keeps a choice already made visible', () => {
    expect(withoutNsfw(works, true, nsfw, (work) => work.id === 'd').map((work) => work.id)).toEqual(['b', 'c', 'd']);
  });
});
