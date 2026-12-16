import { describe, expect, it } from 'vitest';
import type { UpcomingRelease } from '../../../core/api/chapter-updates.models.js';
import {
  calendarDay,
  calendarWindow,
  dayKey,
  daysOfMonth,
  groupReleases,
  releasesByDay,
  shiftMonth,
  upcomingDays,
} from './calendar-dates.js';

const release = (id: string, predictedDate: string): UpcomingRelease => ({
  libraryId: id,
  sourceId: 'source',
  title: id,
  coverUrl: null,
  predictedDate,
});

describe('release calendar civil dates', () => {
  it.each([2023, 2024])('caps December 31 at the end of the following February (%d)', (year) => {
    const window = calendarWindow(new Date(year - 1, 11, 31, 14));

    expect(window.today).toBe(`${year - 1}-12-31`);
    expect(window.from).toBe(`${year - 1}-12-31`);
    expect(window.until).toBe(`${year}-03-01`);
    expect(dayKey(window.firstMonth)).toBe(`${year - 1}-12-01`);
    expect(dayKey(shiftMonth(window.firstMonth, 1))).toBe(`${year}-01-01`);
    expect(dayKey(window.lastMonth)).toBe(`${year}-02-01`);
  });

  it('sends calendar days on both sides of a window spanning a clock change', () => {
    const window = calendarWindow(new Date(2026, 2, 7));

    expect(window.from).toBe('2026-03-07');
    expect(window.until).toBe('2026-05-08');
    expect(daysOfMonth(window.firstMonth).slice(6, 9).map(dayKey)).toEqual(['2026-03-07', '2026-03-08', '2026-03-09']);
  });

  it('reads a predicted date as the same local day in every time zone', () => {
    const day = calendarDay('2026-12-20');

    expect([day.getFullYear(), day.getMonth(), day.getDate(), day.getHours()]).toEqual([2026, 11, 20, 0]);
    expect(dayKey(day)).toBe('2026-12-20');
  });

  it('groups predicted dates of the month, excluding the next month', () => {
    const items = [release('first', '2026-10-31'), release('second', '2026-10-31'), release('third', '2026-11-01')];
    const groups = groupReleases(items, new Date(2026, 9, 1));

    expect([...groups.keys()]).toEqual(['2026-10-31']);
    expect(groups.get('2026-10-31')?.items).toEqual(items.slice(0, 2));
    expect(dayKey(groups.get('2026-10-31')?.date ?? new Date(0))).toBe('2026-10-31');
  });

  it('lists today and the next seven days across the year boundary and groups their releases in day order', () => {
    const days = upcomingDays(new Date(2026, 11, 28, 22), 8);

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
        [
          release('late', '2026-12-27'),
          release('first', '2026-12-28'),
          release('new year', '2027-01-01'),
          release('second', '2026-12-28'),
          release('outside', '2027-01-05'),
        ],
        days,
      ).map((group) => [group.key, group.items.map((item) => item.libraryId)]),
    ).toEqual([
      ['2026-12-28', ['first', 'second']],
      ['2027-01-01', ['new year']],
    ]);
  });
});
