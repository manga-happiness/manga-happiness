import type { UpcomingRelease } from '../../../core/api/chapter-updates.models.js';

export function calendarWindow(now: Date) {
  const year = now.getFullYear();
  const month = now.getMonth();
  const day = now.getDate();
  const firstMonth = new Date(year, month, 1);
  const lastMonth = new Date(year, month + 2, 1);
  const lastDay = Math.min(day, new Date(year, month + 3, 0).getDate());

  return {
    firstMonth,
    lastMonth,
    today: dayKey(now),
    from: dayKey(new Date(year, month, day)),
    until: dayKey(new Date(year, month + 2, lastDay + 1)),
  };
}

export function dayKey(date: Date): string {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
}

/** The local date of a calendar day (`YYYY-MM-DD`), the same day in every time zone. */
export function calendarDay(key: string): Date {
  const [year, month, day] = key.split('-').map(Number);

  return new Date(year ?? 0, (month ?? 1) - 1, day ?? 1);
}

export function shiftMonth(month: Date, offset: number): Date {
  return new Date(month.getFullYear(), month.getMonth() + offset, 1);
}

export function daysOfMonth(month: Date): Date[] {
  const year = month.getFullYear();
  const index = month.getMonth();
  const days = new Date(year, index + 1, 0).getDate();

  return Array.from({ length: days }, (_, day) => new Date(year, index, day + 1));
}

export function groupReleases(releases: readonly UpcomingRelease[], month: Date) {
  const groups = new Map<string, { key: string; date: Date; items: UpcomingRelease[] }>();
  const from = dayKey(month);
  const until = dayKey(shiftMonth(month, 1));

  for (const item of releases) {
    if (item.predictedDate >= from && item.predictedDate < until) {
      const key = item.predictedDate;
      const date = calendarDay(key);
      const group = groups.get(key);

      if (group) {
        group.items.push(item);
      } else {
        groups.set(key, { key, date, items: [item] });
      }
    }
  }

  return groups;
}

/** Today and the days after it, [count] calendar days in all. */
export function upcomingDays(now: Date, count: number): Date[] {
  return Array.from({ length: count }, (_, offset) => new Date(now.getFullYear(), now.getMonth(), now.getDate() + offset));
}

/** The releases of each of [days] that has any, in the order of [days]. */
export function releasesByDay(releases: readonly UpcomingRelease[], days: readonly Date[]) {
  const byKey = new Map<string, UpcomingRelease[]>();

  for (const item of releases) {
    const key = item.predictedDate;

    byKey.set(key, [...(byKey.get(key) ?? []), item]);
  }

  return days.flatMap((date) => {
    const key = dayKey(date);
    const items = byKey.get(key);

    return items ? [{ key, date, items }] : [];
  });
}
