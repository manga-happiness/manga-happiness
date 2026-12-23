import { expect, it } from 'vitest';
import { foldedTitle, matchesAnyTitle } from './folded-title.js';

it('compares names without case, accents or typographic marks', () => {
  expect(foldedTitle('ACADÉMY\u2019S Genius \u2014 Pokémon')).toBe("academy's genius - pokemon");
});

it('finds a work by any of its names', () => {
  expect(matchesAnyTitle(' HONJAMAN ', 'Solo Leveling', ['Na Honjaman'])).toBe(true);
  expect(matchesAnyTitle('solo', 'Solo Leveling')).toBe(true);
  expect(matchesAnyTitle('other', 'Solo Leveling', ['Na Honjaman'])).toBe(false);
  expect(matchesAnyTitle('', 'Solo Leveling')).toBe(true);
});
