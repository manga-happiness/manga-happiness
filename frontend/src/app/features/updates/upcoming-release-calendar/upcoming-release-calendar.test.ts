import '@angular/compiler';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ChapterUpdatesApi } from '../../../core/api/chapter-updates-api.js';
import type { UpcomingReleaseCalendarPage } from '../../../core/api/chapter-updates.models.js';
import { NsfwPreference } from '../../../core/library/nsfw-preference.js';
import { Language } from '../../../core/localization/language.js';
import { UpcomingReleaseCalendar } from './upcoming-release-calendar.js';

const forecast = (id: string, month = 11, day = 18) => ({
  libraryId: id,
  sourceId: 'source',
  title: id,
  coverUrl: null,
  nextCheckAt: new Date(2026, month, day, 12).getTime(),
});

const settle = async () => {
  await Promise.resolve();
  await Promise.resolve();
};

function dialog(hideNsfw: boolean, calendar = vi.fn<ChapterUpdatesApi['calendar']>()) {
  const load = vi.fn().mockResolvedValue(hideNsfw);
  const save = vi.fn();
  const locale = signal('en-US');
  const injector = Injector.create({
    providers: [
      { provide: ChapterUpdatesApi, useValue: { calendar } },
      { provide: NsfwPreference, useValue: { load, save } },
      { provide: Language, useValue: { locale } },
    ],
  });
  const component = runInInjectionContext(injector, () => new UpcomingReleaseCalendar());

  return { component, injector, calendar, locale, save };
}

beforeEach(() => vi.setSystemTime(new Date(2026, 11, 18, 11)));
afterEach(() => vi.useRealTimers());

it('opens on today and the next seven days, marks one dot per forecast up to three and toggles the selected day', async () => {
  const entries = [forecast('first'), forecast('second'), forecast('later', 11, 20), forecast('january', 12)];
  const crowded = ['a', 'b', 'c', 'd'].map((id) => forecast(id, 11, 22));
  const ui = dialog(true, vi.fn<ChapterUpdatesApi['calendar']>().mockResolvedValue({ items: [...entries, ...crowded] }));

  try {
    await settle();
    const { component } = ui;

    expect(component['monthLabel']()).toBe('December 2026');
    expect(component['today']).toBe('2026-12-18');
    expect(component['canGoBack']()).toBe(false);
    expect(
      component['days']()
        .filter((day) => day.hasReleases)
        .map((day) => [day.key, day.markers.length]),
    ).toEqual([
      ['2026-12-18', 2],
      ['2026-12-20', 1],
      ['2026-12-22', 3],
    ]);
    expect(component['selectedReleases']()).toEqual([]);
    const upcoming = () =>
      component['days']()
        .filter((day) => day.upcoming)
        .map((day) => day.key);

    expect(upcoming()).toEqual([
      '2026-12-18',
      '2026-12-19',
      '2026-12-20',
      '2026-12-21',
      '2026-12-22',
      '2026-12-23',
      '2026-12-24',
      '2026-12-25',
    ]);
    expect(component['upcomingReleases']().map((group) => [group.key, group.items])).toEqual([
      ['2026-12-18', entries.slice(0, 2)],
      ['2026-12-20', [entries[2]]],
      ['2026-12-22', crowded],
    ]);
    component['selectDay'](new Date(2026, 11, 18));
    expect(component['selectedReleases']()).toEqual(entries.slice(0, 2));
    expect(upcoming()).toEqual([]);
    component['selectDay'](new Date(2026, 11, 18));
    expect(component['selectedDay']()).toBeNull();
    expect(upcoming()).toHaveLength(8);
    component['selectDay'](new Date(2026, 11, 18));
    expect(component['selectedReleases']()).toEqual(entries.slice(0, 2));
    component['selectDay'](new Date(2026, 11, 20));
    expect(component['selectedReleases']()).toEqual([entries[2]]);
    component['selectDay'](new Date(2026, 11, 21));
    expect(component['selectedReleases']()).toEqual([]);
    expect(component['route']('source', 'first')).toBe('/manga/source/first');
    component['navigate'](1);
    expect(component['monthLabel']()).toBe('January 2027');
    expect(component['selectedDay']()).toBeNull();
    expect(component['selectedReleases']()).toEqual([]);
    component['selectDay'](new Date(2027, 0, 18));
    expect(component['selectedReleases']()).toEqual([entries[3]]);
    component['navigate'](1);
    component['navigate'](1);
    expect(component['monthLabel']()).toBe('February 2027');
    expect(component['canGoForward']()).toBe(false);
    expect(component['selectedReleases']()).toEqual([]);
    ui.locale.set('pt-BR');
    expect(component['monthLabel']()).toBe('fevereiro de 2027');
    expect(ui.calendar).toHaveBeenCalledTimes(1);
  } finally {
    ui.injector.destroy();
  }
});

it.each([true, false])('starts with NSFW preference %s and combines filters within the current month', async (hideNsfw) => {
  let resolveOld!: (result: UpcomingReleaseCalendarPage) => void;
  const calendar = vi
    .fn<ChapterUpdatesApi['calendar']>()
    .mockResolvedValueOnce({ items: [forecast('january', 12)] })
    .mockReturnValueOnce(new Promise((resolve) => (resolveOld = resolve)))
    .mockResolvedValueOnce({ items: [] });
  const ui = dialog(hideNsfw, calendar);

  try {
    await settle();
    const { component } = ui;

    expect(calendar.mock.calls[0]?.slice(2, 4)).toEqual([hideNsfw, []]);
    component['navigate'](1);
    component['selectDay'](new Date(2027, 0, 18));
    expect(component['selectedReleases']()).toHaveLength(1);
    component['setHideNsfw'](!hideNsfw);
    component['setStatuses'](['started', 'downloaded']);
    await settle();
    resolveOld({ items: [forecast('old', 12)] });
    await settle();
    expect(calendar.mock.calls[1]?.[4]?.aborted).toBe(true);
    expect(calendar.mock.calls[2]?.slice(2, 4)).toEqual([!hideNsfw, ['started', 'downloaded']]);
    expect(component['monthLabel']()).toBe('January 2027');
    expect(component['selectedKey']()).toBe('2027-01-18');
    expect(component['selectedReleases']()).toEqual([]);
    expect(component['days']().some((day) => day.hasReleases)).toBe(false);
    expect(ui.save).not.toHaveBeenCalled();
  } finally {
    ui.injector.destroy();
  }
});

it('retries after a failure and cancels an unfinished request on close', async () => {
  let finish!: (result: UpcomingReleaseCalendarPage) => void;
  const calendar = vi
    .fn<ChapterUpdatesApi['calendar']>()
    .mockRejectedValueOnce(new Error('offline'))
    .mockReturnValueOnce(new Promise((resolve) => (finish = resolve)))
    .mockResolvedValueOnce({ items: [forecast('rescheduled', 11, 21)] });
  const first = dialog(true, calendar);

  await settle();
  expect(first.component['state']()).toBe('failed');
  const retry = first.component['load']();

  expect(first.component['state']()).toBe('loading');
  first.injector.destroy();
  expect(calendar.mock.calls[1]?.[4]?.aborted).toBe(true);
  const next = dialog(true, calendar);

  try {
    await settle();
    finish({ items: [forecast('stale')] });
    await retry;
    expect(next.component['selectedDay']()).toBeNull();
    next.component['selectDay'](new Date(2026, 11, 21));
    expect(next.component['selectedReleases']()).toEqual([forecast('rescheduled', 11, 21)]);
    expect(next.component['state']()).toBe('ready');
  } finally {
    next.injector.destroy();
  }
});
