import '@angular/compiler';
import { HttpClient } from '@angular/common/http';
import { Injector, signal } from '@angular/core';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import type { Role } from '../api/auth.models.js';
import { DownloadsApi } from '../api/downloads-api.js';
import { LibraryUpdateErrorsApi } from '../api/library-update-errors-api.js';
import { RuntimeApi } from '../api/runtime-api.js';
import { SourceAvailability } from '../source-availability/source-availability.js';
import { LibraryEntries } from '../library/library-entries.js';
import { fakeAuthSession } from '../auth/auth-session.fake.js';
import { AuthSession } from '../auth/auth-session.js';
import { RuntimeStatus } from './runtime-status.js';
import { SseCoordinator } from './sse-coordinator.js';

interface Election {
  /** The election channel; the library elects one leader per channel name. */
  channel: string;
  isLeader: boolean;
  onduplicate?: () => void;
  grant(): void;
  die(): Promise<void>;
}

const transport = vi.hoisted(() => ({
  elections: [] as Election[],
  messages: [] as Record<string, unknown>[],
  deliver: (() => {}) as (message: object) => void,
  unavailable: false,
}));

vi.mock('broadcast-channel', () => {
  class Channel {
    static open = new Set<Channel>();
    onmessage: ((message: object) => void) | null = null;

    constructor(readonly name: string) {
      if (transport.unavailable) {
        throw new Error('Coordination unavailable');
      }

      Channel.open.add(this);
    }

    async postMessage(message: Record<string, unknown>) {
      transport.messages.push(message);

      for (const peer of Channel.open) {
        if (peer !== this && peer.name === this.name) {
          queueMicrotask(() => peer.onmessage?.(message));
        }
      }
    }

    async close() {
      Channel.open.delete(this);
    }
  }

  transport.deliver = (message) => {
    for (const peer of Channel.open) {
      peer.onmessage?.(message);
    }
  };

  return {
    BroadcastChannel: Channel,
    createLeaderElection: (channel: Channel) => {
      const leadership = Promise.withResolvers<void>();
      const election: Election = {
        channel: channel.name,
        isLeader: false,
        grant() {
          if (transport.elections.some((other) => other !== election && other.isLeader && other.channel === election.channel)) {
            throw new Error(`Another tab leads ${election.channel}`);
          }

          election.isLeader = true;
          leadership.resolve();
        },
        die: vi.fn(async () => {
          election.isLeader = false;
        }),
      };

      transport.elections.push(election);

      return Object.assign(election, { awaitLeadership: () => leadership.promise });
    },
  };
});

class Stream extends EventTarget {
  static opened: Stream[] = [];
  readonly CLOSED = 2;
  readyState = 0;
  onopen: (() => void) | null = null;
  onerror: (() => void) | null = null;
  close = vi.fn();

  constructor(readonly url: string) {
    super();
    Stream.opened.push(this);
  }

  event(type: string, data?: unknown) {
    this.dispatchEvent(new MessageEvent(type, { data: JSON.stringify(data) }));
  }
}

const injectors: ReturnType<typeof Injector.create>[] = [];
const snapshot = (cursor: number, jobs: object[] = []) => ({ cursor, jobs, sessions: [], interventions: [] });
const settle = () => vi.advanceTimersByTimeAsync(0);

beforeEach(() => {
  Stream.opened = [];
  transport.elections = [];
  transport.messages = [];
  transport.unavailable = false;
  vi.useFakeTimers();
  vi.stubGlobal('EventSource', Stream);
  vi.stubGlobal('window', new EventTarget());
});

afterEach(async () => {
  for (const injector of injectors.splice(0)) {
    injector.destroy();
  }

  await settle();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

function tab(role: Role | null = 'curator') {
  const auth = fakeAuthSession(role);
  const sources = {
    busySources: signal(new Set<string>()),
    reloadSources: vi.fn(async () => {}),
    reloadSourceManagement: vi.fn(async () => {}),
  };
  const library = { reload: vi.fn(async () => []) };
  const downloads = { snapshot: vi.fn(async () => snapshot(5)) };
  const updateErrors = { count: vi.fn(async () => ({ total: 0 })) };
  const injector = Injector.create({
    providers: [
      RuntimeStatus,
      { provide: AuthSession, useValue: auth },
      { provide: LibraryEntries, useValue: library },
      { provide: SourceAvailability, useValue: sources },
      { provide: DownloadsApi, useValue: downloads },
      { provide: LibraryUpdateErrorsApi, useValue: updateErrors },
      RuntimeApi,
      { provide: HttpClient, useValue: {} },
    ],
  });

  injectors.push(injector);

  return { runtime: injector.get(RuntimeStatus), auth, sources, library, downloads, updateErrors };
}

async function grant(index: number) {
  transport.elections[index]!.grant();
  await settle();

  return Stream.opened.at(-1)!;
}

it('reads the number of works with update errors at the start and on every notice, in each curator tab', async () => {
  const owner = tab('curator');
  const follower = tab('admin');

  owner.updateErrors.count.mockResolvedValue({ total: 4 });
  follower.updateErrors.count.mockResolvedValue({ total: 4 });
  await Promise.all([owner.runtime.initialize(), follower.runtime.initialize()]);
  expect(owner.runtime.updateErrors()).toBe(4);
  const stream = await grant(0);
  const changed = vi.fn();
  const stop = follower.runtime.onLibraryUpdateErrorsChange(changed);

  owner.updateErrors.count.mockResolvedValue({ total: 3 });
  follower.updateErrors.count.mockResolvedValue({ total: 3 });
  stream.event('library-update-errors', { revision: 2 });
  await settle();
  expect(owner.runtime.updateErrors()).toBe(3);
  expect(follower.runtime.updateErrors()).toBe(3);
  expect(changed).toHaveBeenCalledOnce();
  stop();
  stream.event('library-update-errors', { revision: 3 });
  await settle();
  expect(changed).toHaveBeenCalledOnce();
});

it('never reads the update errors for a reader', async () => {
  const reader = tab('reader');

  await reader.runtime.initialize();
  const stream = await grant(0);

  stream.event('library-update-errors', { revision: 2 });
  await settle();
  expect(reader.updateErrors.count).not.toHaveBeenCalled();
  expect(reader.runtime.updateErrors()).toBe(0);
});

it('forwards only the reading history revision from the elected tab to followers', async () => {
  const owner = tab('reader');
  const follower = tab('reader');

  await Promise.all([owner.runtime.initialize(), follower.runtime.initialize()]);
  const stream = await grant(0);

  stream.event('reading-history', { revision: 7, entries: ['never forwarded'] });
  await settle();
  expect(owner.runtime.readingHistoryRevision()).toBe(1);
  expect(follower.runtime.readingHistoryRevision()).toBe(1);
  const notice = transport.messages.find((message) => message['area'] === 'reading-history');

  expect(notice).toMatchObject({ kind: 'invalidate', area: 'reading-history', revision: 7 });
  expect(notice).not.toHaveProperty('entries');
});

it.each<Role>(['reader', 'curator', 'admin'])('forwards update revisions without feed data for %s', async (role) => {
  const owner = tab(role);
  const follower = tab(role);

  await Promise.all([owner.runtime.initialize(), follower.runtime.initialize()]);
  const stream = await grant(0);

  stream.event('updates', { revision: 8, chapters: ['private'] });
  await settle();

  expect(owner.runtime.updatesRevision()).toBe(1);
  expect(follower.runtime.updatesRevision()).toBe(1);
  const notice = transport.messages.find((message) => message['area'] === 'updates');

  expect(notice).toMatchObject({ kind: 'invalidate', area: 'updates', revision: 8 });
  expect(notice).not.toHaveProperty('chapters');
});

it('opens one SSE after election, updates followers, and answers tabs joining an idle stream', async () => {
  const owner = tab();
  const follower = tab();

  await Promise.all([owner.runtime.initialize(), follower.runtime.initialize(), owner.runtime.initialize()]);
  expect(Stream.opened).toHaveLength(0);

  const stream = await grant(0);

  expect(Stream.opened.map((opened) => opened.url)).toEqual(['api/events']);
  stream.onopen?.();
  await settle();
  expect(owner.runtime.connection()).toBe('connection.connected');
  expect(follower.runtime.connection()).toBe('connection.connected');

  const lateTab = tab();

  await lateTab.runtime.initialize();
  await settle();
  expect(lateTab.runtime.connection()).toBe('connection.connected');
  expect(lateTab.runtime.snapshot().cursor).toBe(5);
  expect(Stream.opened).toHaveLength(1);

  const initial = follower.sources.reloadSourceManagement.mock.calls.length;

  await vi.advanceTimersByTimeAsync(60000);
  expect(follower.sources.reloadSourceManagement).toHaveBeenCalledTimes(initial);
  stream.event('source-management', { protectedContent: 'owner-only' });
  await settle();
  expect(follower.sources.reloadSourceManagement).toHaveBeenCalledTimes(initial + 1);
  stream.event('snapshot', { ...snapshot(4), jobs: [{ id: 'old', status: 'QUEUED' }] });
  expect(owner.runtime.snapshot().cursor).toBe(5);

  follower.downloads.snapshot.mockResolvedValue(snapshot(6, [{ id: 'job', status: 'QUEUED' }]));
  stream.event('snapshot', snapshot(6, [{ id: 'job', status: 'QUEUED' }]));
  await settle();
  expect(owner.runtime.activeJobs()).toBe(1);
  expect(follower.runtime.activeJobs()).toBe(1);
  expect(JSON.stringify(transport.messages)).not.toMatch(/owner-only|"jobs"|"sessions"|"interventions"/);
});

it('reconciles after leader exit, ignores late old messages and reconciles on native reconnect', async () => {
  const owner = tab();
  const follower = tab();

  await Promise.all([owner.runtime.initialize(), follower.runtime.initialize()]);
  const first = await grant(0);

  first.onopen?.();
  await settle();
  const oldStatus = transport.messages.find((message) => message.status === 'connected')!;
  const reads = follower.library.reload.mock.calls.length;

  owner.auth.endSession();
  expect(first.close).toHaveBeenCalledBefore(transport.elections[0]!.die);

  const second = await grant(1);

  second.onopen?.();
  await settle();
  expect(follower.library.reload).toHaveBeenCalledTimes(reads + 1);
  const remainingTab = tab();

  await remainingTab.runtime.initialize();
  await settle();
  second.onerror?.();
  await settle();
  transport.deliver({ ...oldStatus, sequence: 100 });
  expect(remainingTab.runtime.connection()).toBe('connection.reconnecting');
  second.onopen?.();
  await settle();
  expect(remainingTab.runtime.connection()).toBe('connection.connected');
});

it('closes a duplicate before re-entering the election and recovers a page that was hidden', async () => {
  const owner = tab();

  await owner.runtime.initialize();
  const first = await grant(0);

  transport.elections[0]!.onduplicate?.();
  expect(first.close).toHaveBeenCalledOnce();
  await vi.advanceTimersByTimeAsync(750);
  const second = await grant(1);

  window.dispatchEvent(new Event('pagehide'));
  expect(second.close).toHaveBeenCalledOnce();
  window.dispatchEvent(new Event('pageshow'));
  await settle();
  expect(transport.elections).toHaveLength(3);
  await grant(2);
  expect(Stream.opened).toHaveLength(3);
});

it('opens no independent SSE when coordination fails or the election is disposed', async () => {
  transport.unavailable = true;
  const unavailable = tab();

  await unavailable.runtime.initialize();
  expect(unavailable.runtime.connection()).toBe('connection.disconnected');
  expect(Stream.opened).toHaveLength(0);

  transport.unavailable = false;
  const disposed = tab();

  await disposed.runtime.initialize();
  injectors.pop()!.destroy();
  await grant(0);
  expect(Stream.opened).toHaveLength(0);
});

it('gives readers searchable sources only, and revalidates the session in every tab on expiry', async () => {
  const owner = tab('reader');
  const follower = tab('reader');
  const anonymous = tab(null);

  await Promise.all([owner.runtime.initialize(), follower.runtime.initialize(), anonymous.runtime.initialize()]);
  expect(transport.elections).toHaveLength(2);
  const stream = await grant(0);

  stream.event('library');
  stream.event('snapshot', snapshot(6));
  expect(owner.library.reload).not.toHaveBeenCalled();
  expect(owner.sources.reloadSources).toHaveBeenCalledOnce();
  expect(follower.downloads.snapshot).not.toHaveBeenCalled();
  stream.event('session');
  await settle();
  expect(stream.close).toHaveBeenCalledOnce();
  expect(owner.auth.authenticated()).toBe(false);
  expect(follower.auth.authenticated()).toBe(false);
});

it('retries a permanently closed stream only in the owner when the verified session is valid', async () => {
  const owner = tab();
  const follower = tab();

  vi.spyOn(owner.auth, 'revalidateEventsSession').mockResolvedValue(undefined);
  vi.spyOn(follower.auth, 'revalidateEventsSession').mockResolvedValue(undefined);
  await Promise.all([owner.runtime.initialize(), follower.runtime.initialize()]);
  const first = await grant(0);

  first.readyState = first.CLOSED;
  first.onerror?.();
  await settle();
  expect(first.close).toHaveBeenCalledOnce();
  expect(owner.auth.revalidateEventsSession).toHaveBeenCalledWith(false);
  expect(follower.auth.revalidateEventsSession).toHaveBeenCalledWith(false);
  await vi.advanceTimersByTimeAsync(1000);
  expect(Stream.opened).toHaveLength(2);
  expect(transport.elections).toHaveLength(2);
});

it('coalesces invalidations and rejects outstanding snapshots after a role or account change', async () => {
  const owner = tab();
  const follower = tab();

  await Promise.all([owner.runtime.initialize(), follower.runtime.initialize()]);
  const stream = await grant(0);
  const slow = Promise.withResolvers<ReturnType<typeof snapshot>>();
  const calls = follower.downloads.snapshot.mock.calls.length;

  follower.downloads.snapshot.mockReturnValueOnce(slow.promise).mockResolvedValue(snapshot(9));
  stream.event('snapshot', snapshot(6));
  await settle();
  stream.event('snapshot', snapshot(7));
  stream.event('snapshot', snapshot(8));
  slow.resolve(snapshot(6));
  await settle();
  expect(follower.downloads.snapshot).toHaveBeenCalledTimes(calls + 2);
  expect(follower.runtime.snapshot().cursor).toBe(9);

  const previousRole = Promise.withResolvers<ReturnType<typeof snapshot>>();

  follower.downloads.snapshot.mockReturnValueOnce(previousRole.promise);
  const refresh = follower.runtime.refresh();

  await settle();
  follower.auth.setRole('reader');
  previousRole.resolve(snapshot(10));
  await refresh;
  expect(follower.runtime.snapshot().cursor).toBe(0);
  stream.event('snapshot', snapshot(11));
  await settle();
  expect(follower.downloads.snapshot).toHaveBeenCalledTimes(calls + 3);

  follower.auth.setRole('curator');
  await settle();
  const previousAccount = Promise.withResolvers<ReturnType<typeof snapshot>>();

  follower.downloads.snapshot.mockReturnValueOnce(previousAccount.promise).mockResolvedValue(snapshot(12));
  const previousRefresh = follower.runtime.refresh();

  await settle();
  follower.auth.setUser({ id: 'other-user', username: 'bia', role: 'curator' });
  await settle();
  previousAccount.resolve(snapshot(13));
  await previousRefresh;
  expect(follower.runtime.snapshot().cursor).toBe(12);
});

it('lets follower tabs apply backup and log notices that carry only the area and the revision', async () => {
  const owner = tab('admin');
  const follower = tab('admin');
  const curator = tab('curator');

  await Promise.all([owner.runtime.initialize(), follower.runtime.initialize(), curator.runtime.initialize()]);
  const stream = await grant(0);

  stream.onopen?.();
  await settle();
  const backups = vi.fn();

  follower.runtime.onBackupChange(backups);
  transport.messages = [];
  stream.event('backup', { revision: 3 });
  stream.event('logs', { revision: 41 });
  await settle();

  expect(backups).toHaveBeenCalledTimes(1);
  expect(follower.runtime.backupRevision()).toBe(1);
  expect(owner.runtime.logsRevision()).toBe(41);
  expect(follower.runtime.logsRevision()).toBe(41);
  expect(curator.runtime.logsRevision()).toBe(0);
  const invalidations = transport.messages.filter((message) => message.kind === 'invalidate');

  expect(invalidations.map((message) => [message.area, message.revision])).toEqual([
    ['backup', 3],
    ['logs', 41],
  ]);
  expect(invalidations.every((message) => Object.keys(message).sort().join() === 'area,kind,leader,revision,sequence')).toBe(true);

  stream.event('logs', { revision: 42 });
  await settle();
  expect(follower.runtime.logsRevision()).toBe(42);
});

it('calls chapter maintenance listeners of administrators only, in the leader and follower tabs', async () => {
  const owner = tab('admin');
  const follower = tab('admin');
  const curator = tab('curator');

  await Promise.all([owner.runtime.initialize(), follower.runtime.initialize(), curator.runtime.initialize()]);
  const stream = await grant(0);

  stream.onopen?.();
  await settle();
  const leader = vi.fn();
  const other = vi.fn();
  const denied = vi.fn();

  owner.runtime.onChapterMaintenanceChange(leader);
  const stop = follower.runtime.onChapterMaintenanceChange(other);

  curator.runtime.onChapterMaintenanceChange(denied);
  transport.messages = [];
  stream.event('chapter-maintenance', { revision: 5 });
  await settle();

  expect(leader).toHaveBeenCalledTimes(1);
  expect(other).toHaveBeenCalledTimes(1);
  expect(denied).not.toHaveBeenCalled();
  expect(transport.messages.filter((message) => message.kind === 'invalidate').map((message) => [message.area, message.revision])).toEqual([
    ['chapter-maintenance', 5],
  ]);

  stop();
  stream.event('chapter-maintenance', { revision: 6 });
  await settle();
  expect(leader).toHaveBeenCalledTimes(2);
  expect(other).toHaveBeenCalledTimes(1);
});

it('keeps the tabs of another build on their own channels, so they never stand in for the current build', async () => {
  // A tab loaded before an update, elected first, whose code knows no chapter maintenance notices.
  const earlier = {
    openEvents: vi.fn(() => new Stream('api/events') as unknown as EventSource),
    status: vi.fn(),
    invalidate: vi.fn(),
    snapshot: vi.fn(() => undefined),
    session: vi.fn(async () => {}),
  };
  const previous = new SseCoordinator(earlier as unknown as ConstructorParameters<typeof SseCoordinator>[0], 'previous-build');

  previous.join();
  const previousStream = await grant(0);

  previousStream.onopen?.();
  await settle();

  const owner = tab('admin');
  const follower = tab('admin');

  await Promise.all([owner.runtime.initialize(), follower.runtime.initialize()]);
  const [earlierElection, ...current] = transport.elections.map((election) => election.channel);

  expect(current).toHaveLength(2);
  expect(new Set(current).size).toBe(1);
  expect(current[0]).not.toBe(earlierElection);

  const stream = await grant(1);

  stream.onopen?.();
  await settle();
  expect(Stream.opened).toEqual([previousStream, stream]);
  expect(follower.runtime.connection()).toBe('connection.connected');
  const leader = vi.fn();
  const other = vi.fn();

  owner.runtime.onChapterMaintenanceChange(leader);
  follower.runtime.onChapterMaintenanceChange(other);
  stream.event('chapter-maintenance', { revision: 5 });
  await settle();
  expect(leader).toHaveBeenCalledTimes(1);
  expect(other).toHaveBeenCalledTimes(1);

  // The earlier tab's notices stay on its own channel.
  const reads = [owner.library.reload.mock.calls.length, follower.library.reload.mock.calls.length];

  previousStream.event('library');
  await settle();
  expect(earlier.invalidate).toHaveBeenCalledWith('library', undefined);
  expect([owner.library.reload.mock.calls.length, follower.library.reload.mock.calls.length]).toEqual(reads);
  previous.dispose();
});
