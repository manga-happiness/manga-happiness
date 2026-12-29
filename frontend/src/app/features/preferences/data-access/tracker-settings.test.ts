import '@angular/compiler';
import { DOCUMENT } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { TrackersApi } from '../../../core/api/trackers-api.js';
import type { TrackerConnection } from '../../../core/api/trackers.models.js';
import { TrackerSettings } from './tracker-settings.js';

const connection = (id: string, provider: string): TrackerConnection => ({
  id,
  provider,
  accountName: id,
  state: 'connected',
  sendOnRead: true,
  syncOnOpen: false,
  librarySync: 'off',
  librarySyncedAt: null,
  createdAt: 1,
  updatedAt: 1,
});

it('keeps the triggers of each connection as a draft, across reloads, until the page confirms them', async () => {
  const mal = connection('c1', 'myanimelist');
  const kitsu = connection('c2', 'kitsu');
  let stored = [mal, kitsu];
  const disconnect = vi.fn(async () => undefined);
  const injector = Injector.create({
    providers: [
      TrackerSettings,
      { provide: TrackersApi, useValue: { list: vi.fn(async () => ({ providers: [], connections: stored })), disconnect } },
      { provide: DOCUMENT, useValue: { defaultView: null } },
    ],
  });
  const trackers = injector.get(TrackerSettings);

  try {
    await trackers.load();
    expect(trackers.loaded()).toBe(true);
    trackers.editTriggers(mal, { syncOnOpen: true });
    trackers.editTriggers(kitsu, { sendOnRead: false, librarySync: 'every-24-hours' });
    expect(trackers.connections()).toEqual([mal, kitsu]);
    expect(trackers.draft()).toEqual({
      connections: [
        { id: 'c1', sendOnRead: true, syncOnOpen: true, librarySync: 'off' },
        { id: 'c2', sendOnRead: false, syncOnOpen: false, librarySync: 'every-24-hours' },
      ],
    });

    // Removing a connection is direct and keeps the draft of the other one.
    stored = [mal];
    await trackers.disconnect(kitsu);
    expect(disconnect).toHaveBeenCalledWith('c2');
    await trackers.load();
    expect(trackers.draft()).toEqual({ connections: [{ id: 'c1', sendOnRead: true, syncOnOpen: true, librarySync: 'off' }] });

    trackers.applySaved([{ ...mal, syncOnOpen: true, librarySync: 'every-12-hours' }]);
    expect(trackers.triggers(mal)).toEqual({ sendOnRead: true, syncOnOpen: false, librarySync: 'off' });
    expect(trackers.draft()).toEqual({ connections: [{ id: 'c1', sendOnRead: true, syncOnOpen: true, librarySync: 'every-12-hours' }] });
  } finally {
    injector.destroy();
  }
});

it('stays on the screen and names the address to register when the service refuses this server', async () => {
  const url = 'https://manga.example.org/trackers/callback/myanimelist';
  const assign = vi.fn();
  const authorize = vi
    .fn()
    .mockRejectedValueOnce(new HttpErrorResponse({ status: 422, error: { code: 'TRACKER_REDIRECT_REFUSED', redirectUri: url } }))
    .mockResolvedValueOnce({ authorizationUrl: 'https://tracker.invalid/authorize' });
  const injector = Injector.create({
    providers: [
      TrackerSettings,
      { provide: TrackersApi, useValue: { authorize } },
      { provide: DOCUMENT, useValue: { defaultView: { location: { assign } } } },
    ],
  });
  const trackers = injector.get(TrackerSettings);

  try {
    await trackers.connect('myanimelist', 'c1');
    expect(assign).not.toHaveBeenCalled();
    expect(trackers.error()).toEqual({ id: 'c1', key: 'trackerErrors.REDIRECT_REFUSED', params: { url } });
    expect(trackers.busy().size).toBe(0);

    await trackers.connect('myanimelist', 'c1');
    expect(trackers.error()).toBeNull();
    expect(assign).toHaveBeenCalledWith('https://tracker.invalid/authorize');
  } finally {
    injector.destroy();
  }
});
