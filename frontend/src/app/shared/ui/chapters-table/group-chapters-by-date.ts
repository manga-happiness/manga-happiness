import type { ChapterTableGroup } from './chapters-table.js';

export function groupChaptersByDate<T>(entries: readonly T[], timestamp: (entry: T) => number, locale: string): ChapterTableGroup<T>[] {
  const formatter = new Intl.DateTimeFormat(locale, { dateStyle: 'full' });
  const groups = new Map<string, ChapterTableGroup<T>>();

  for (const entry of entries) {
    const date = new Date(timestamp(entry));
    const day = date.toDateString();
    const group = groups.get(day);

    if (group) {
      group.entries.push(entry);
    } else {
      groups.set(day, { day, label: formatter.format(date), entries: [entry] });
    }
  }

  return [...groups.values()];
}
