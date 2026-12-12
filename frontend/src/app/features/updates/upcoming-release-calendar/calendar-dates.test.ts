import { describe, expect, it } from 'vitest';
import type { UpcomingRelease } from '../../../core/api/chapter-updates.models.js';
import { calendarWindow, dayKey, daysOfMonth, groupReleases, releasesByDay, shiftMonth, upcomingDays } from './calendar-dates.js';

describe('release calendar civil dates', () => {
  it.each([2023, 2024])('caps December 31 at the end of the following February (%d)', (year) => {
    const window = calendarWindow(new Date(year - 1, 11, 31, 14));

    expect(window.today).toBe(`${year - 1}-12-31`);
    expect(window.from).toBe(new Date(year - 1, 11, 31).getTime());
    expect(window.until).toBe(new Date(year, 2, 1).getTime());
    expect(dayKey(window.firstMonth)).toBe(`${year - 1}-12-01`);
    expect(dayKey(shiftMonth(window.firstMonth, 1))).toBe(`${year}-01-01`);
    expect(dayKey(window.lastMonth)).toBe(`${year}-02-01`);
    expect(dayKey(new Date(window.until - 1))).toBe(`${year}-02-${year === 2024 ? 29 : 28}`);
  });

  it('uses midnight on both sides of a window spanning a clock change', () => {
    const window = calendarWindow(new Date(2026, 2, 7));
    const lastIncludedInstant = new Date(window.until - 1);
    const atMidnight = new Date(2026, 2, 8);
    const followingMidnight = new Date(2026, 2, 9);

    expect(dayKey(new Date(window.from))).toBe('2026-03-07');
    expect(dayKey(lastIncludedInstant)).toBe('2026-05-07');
    expect(lastIncludedInstant.getHours()).toBe(23);
    expect(window.until).toBe(new Date(2026, 4, 8).getTime());
    expect(daysOfMonth(window.firstMonth).slice(6, 9).map(dayKey)).toEqual(['2026-03-07', '2026-03-08', '2026-03-09']);

    if (Intl.DateTimeFormat().resolvedOptions().timeZone === 'America/New_York') {
      expect(followingMidnight.getTime() - atMidnight.getTime()).toBe(23 * 60 * 60 * 1000);
    }
  });

  it('groups instants on their local date, excluding the next month', () => {
    const entry = (title: string, nextCheckAt: number): UpcomingRelease => ({
      libraryId: title,
      sourceId: 'source',
      title,
      coverUrl: null,
      nextCheckAt,
    });
    const nextMonth = new Date(2026, 10, 1).getTime();
    const items = [entry('first', nextMonth - 3_600_000), entry('second', nextMonth - 1), entry('third', nextMonth)];
    const groups = groupReleases(items, new Date(2026, 9, 1));

    expect([...groups.keys()]).toEqual(['2026-10-31']);
    expect(groups.get('2026-10-31')?.items).toEqual(items.slice(0, 2));
  });
  it('lists today and the next seven days across the year boundary and groups their releases in day order', () => {
    const days = upcomingDays(new Date(2026, 11, 28, 22), 8);
    const release = (id: string, day: number, hour = 12): UpcomingRelease => ({
      libraryId: id,
      sourceId: 'source',
      title: id,
      coverUrl: null,
      nextCheckAt: new Date(2026, 11, day, hour).getTime(),
    });

    expect(days.map(dayKey)).toEqual([
      '2026-12-28',
      '2026-12-29',
      '2026-12-30',
      '2026-12-31',
      '2027-01-01',
      '2027-01-02',
      '2027-01-03',
      '2027-01-04',
    ]);
    expect(
      releasesByDay(
        [release('late', 27), release('first', 28, 9), release('new year', 32), release('second', 28, 20), release('outside', 36)],
        days,
      ).map((group) => [group.key, group.items.map((item) => item.libraryId)]),
    ).toEqual([
      ['2026-12-28', ['first', 'second']],
      ['2027-01-01', ['new year']],
    ]);
  });
});
