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
    from: new Date(year, month, day).getTime(),
    until: new Date(year, month + 2, lastDay + 1).getTime(),
  };
}

export function dayKey(date: Date): string {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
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
  const until = shiftMonth(month, 1).getTime();

  for (const item of releases) {
    if (item.nextCheckAt >= month.getTime() && item.nextCheckAt < until) {
      const date = new Date(item.nextCheckAt);
      const key = dayKey(date);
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
    const key = dayKey(new Date(item.nextCheckAt));

    byKey.set(key, [...(byKey.get(key) ?? []), item]);
  }

  return days.flatMap((date) => {
    const key = dayKey(date);
    const items = byKey.get(key);

    return items ? [{ key, date, items }] : [];
  });
}
