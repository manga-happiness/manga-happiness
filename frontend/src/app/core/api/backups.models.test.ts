import { describe, expect, it } from 'vitest';
import { groupBlocked, normalizeGroups, toggleGroup, type BackupGroupInfo } from './backups.models.js';

const groups: BackupGroupInfo[] = [
  { id: 'settings', requires: [] },
  { id: 'server-library', requires: [] },
  { id: 'personal-libraries', requires: ['server-library', 'users'] },
  { id: 'users', requires: [] },
  { id: 'trackers', requires: ['users'] },
  { id: 'secrets', requires: [] },
  { id: 'server-default-categories', requires: ['server-library'] },
  { id: 'personal-default-categories', requires: ['personal-libraries', 'users'] },
];

describe('backup group selection', () => {
  it('keeps users optional and unchecks the groups kept per account without them', () => {
    expect(normalizeGroups([], groups)).toEqual([]);
    expect(groupBlocked(groups[3]!, [])).toBe(false);
    const all = normalizeGroups(['server-library', 'personal-libraries', 'users', 'trackers', 'settings'], groups);
    const without = toggleGroup(all, 'users', false, groups);

    expect(without).toEqual(['settings', 'server-library']);
    expect(groupBlocked(groups[4]!, without)).toBe(true);
    expect(toggleGroup(without, 'trackers', true, groups)).toEqual(['settings', 'server-library']);
  });

  it('unchecking the server library unchecks and disables personal libraries', () => {
    const all = normalizeGroups(['server-library', 'personal-libraries', 'users', 'trackers'], groups);

    expect(all).toEqual(['server-library', 'personal-libraries', 'users', 'trackers']);
    const without = toggleGroup(all, 'server-library', false, groups);

    expect(without).toEqual(['users', 'trackers']);
    expect(groupBlocked(groups[2]!, without)).toBe(true);
    // Checking a blocked group does nothing until its prerequisite is back.
    expect(toggleGroup(without, 'personal-libraries', true, groups)).toEqual(['users', 'trackers']);
  });

  it('default category groups are optional and leave with the library they need', () => {
    const all = normalizeGroups(
      ['server-library', 'server-default-categories', 'personal-libraries', 'personal-default-categories', 'users'],
      groups,
    );

    expect(all).toEqual(['server-library', 'personal-libraries', 'users', 'server-default-categories', 'personal-default-categories']);
    // Each default group can be unchecked alone, keeping its library.
    expect(toggleGroup(all, 'server-default-categories', false, groups)).toEqual([
      'server-library',
      'personal-libraries',
      'users',
      'personal-default-categories',
    ]);
    // Unchecking the personal libraries unchecks and disables the personal defaults.
    const withoutPersonal = toggleGroup(all, 'personal-libraries', false, groups);

    expect(withoutPersonal).toEqual(['server-library', 'users', 'server-default-categories']);
    expect(groupBlocked(groups[7]!, withoutPersonal)).toBe(true);
    expect(toggleGroup(withoutPersonal, 'personal-default-categories', true, groups)).toEqual(withoutPersonal);
    // Unchecking the server library takes every library group with it.
    expect(toggleGroup(all, 'server-library', false, groups)).toEqual(['users']);
    expect(groupBlocked(groups[6]!, ['users'])).toBe(true);
    // Without "Usuários" the personal defaults go too.
    expect(toggleGroup(all, 'users', false, groups)).toEqual(['server-library', 'server-default-categories']);
  });

  it('keeps personal libraries optional while the server library is checked', () => {
    const catalog = toggleGroup(['users'], 'server-library', true, groups);

    expect(groupBlocked(groups[2]!, catalog)).toBe(false);
    expect(catalog).toEqual(['server-library', 'users']);
    expect(toggleGroup(catalog, 'personal-libraries', true, groups)).toEqual(['server-library', 'personal-libraries', 'users']);
  });
});
