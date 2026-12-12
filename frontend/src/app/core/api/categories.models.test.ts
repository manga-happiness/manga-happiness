import { describe, expect, it } from 'vitest';
import { UNCATEGORIZED, ruleAdmits, validCategoryName } from './categories.models.js';

describe('category rules', () => {
  it('admit every work when empty and let exclusion win', () => {
    expect(ruleAdmits({ include: [], exclude: [] }, [])).toBe(true);
    expect(ruleAdmits({ include: ['weekly'], exclude: ['paused'] }, ['weekly', 'paused'])).toBe(false);
    expect(ruleAdmits({ include: ['weekly'], exclude: [] }, ['weekly'])).toBe(true);
    expect(ruleAdmits({ include: ['weekly'], exclude: [] }, ['other'])).toBe(false);
  });

  it('treat works without categories through "Sem categoria"', () => {
    expect(ruleAdmits({ include: [UNCATEGORIZED], exclude: [] }, [])).toBe(true);
    expect(ruleAdmits({ include: [UNCATEGORIZED], exclude: [] }, ['weekly'])).toBe(false);
    expect(ruleAdmits({ include: [], exclude: [UNCATEGORIZED] }, [])).toBe(false);
  });

  it('accept names of 1 to 64 characters after trimming', () => {
    expect(validCategoryName('  Semanal ')).toBe(true);
    expect(validCategoryName('   ')).toBe(false);
    expect(validCategoryName('x'.repeat(65))).toBe(false);
  });
});
