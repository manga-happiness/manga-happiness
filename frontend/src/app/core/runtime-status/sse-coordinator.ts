import { BroadcastChannel, createLeaderElection } from 'broadcast-channel';
import type { LeaderElector } from 'broadcast-channel';
import type { RuntimeApi } from '../api/runtime-api.js';

type EventsStream = ReturnType<RuntimeApi['events']>;

type Connection = 'connecting' | 'connected' | 'reconnecting' | 'disconnected';

/**
 * Every invalidation the stream sends. The leader listens to them and followers accept exactly
 * these, so a new area reaches every tab. A notice carries only the area and a revision.
 */
const invalidationAreas = [
  'snapshot',
  'source-management',
  'library',
  'backup',
  'logs',
  'chapter-maintenance',
  'imports',
  'library-update-errors',
  'chapter-status',
  'reading-history',
  'updates',
] as const;

type Invalidation = (typeof invalidationAreas)[number];

/** The revision of a `{ revision }` event body, or undefined. */
function revisionOf(data: unknown): number | undefined {
  try {
    const revision = (JSON.parse(String(data)) as { revision?: unknown }).revision;

    return Number.isSafeInteger(revision) ? (revision as number) : undefined;
  } catch {
    return undefined;
  }
}

type SessionNotice = 'changed' | 'ended';

interface LeaderMessage {
  leader: number;
  sequence: number;
}

type Notice =
  | { kind: 'hello' }
  | { kind: 'session'; reason: SessionNotice }
  | (LeaderMessage & { kind: 'status'; status: Connection; opened: number })
  | (LeaderMessage & { kind: 'invalidate'; area: Invalidation; revision: number | undefined });

interface Receiver {
  openEvents(): EventsStream;
  status(status: Connection, reconnected: boolean): void;
  invalidate(area: Invalidation, revision?: number): void;
  snapshot(data: string): number | undefined;
  session(reason: SessionNotice): Promise<void>;
}

interface Election {
  channel: BroadcastChannel;
  elector: LeaderElector;
}

/**
 * Replaced at build time by `scripts/angular-cli.mjs`, which runs `ng build` and `ng serve` with a
 * new random value each time (`--define MANGA_FRONTEND_BUILD="…"`). It is undeclared where nothing
 * defines it, such as unit tests or an `ng` run outside the npm scripts.
 */
declare const MANGA_FRONTEND_BUILD: string | undefined;

/**
 * The frontend build this code belongs to. It names the news and election channels, so only tabs
 * of the same build cooperate: a tab loaded before an update keeps electing its own leader, which
 * listens only to the areas its code knows, and never stands in for the tabs of the current build.
 * Every production build and every development server start gets a new identifier.
 */
const frontendBuild = typeof MANGA_FRONTEND_BUILD === 'string' && MANGA_FRONTEND_BUILD ? MANGA_FRONTEND_BUILD : 'unversioned';

/** The news channel of one build; its election channel adds `-election`. */
function channelName(build: string) {
  return `manga-happiness-events-v1-${build}`;
}

/**
 * Owns the browser resources. Only the elected tab of each build can create an EventSource; tabs
 * of other builds use other channels and elect their own leader.
 */
export class SseCoordinator {
  private channel: BroadcastChannel<Notice> | undefined;
  private election: Election | undefined;
  private stream: EventsStream | undefined;
  private retry: ReturnType<typeof setTimeout> | undefined;
  private active = false;
  private disposed = false;
  private paused = false;
  private pageVisit = 0;
  private retryDelay = 1000;
  private leader = 0;
  private sequence = 0;
  private opened = 0;
  private lastLeader = 0;
  private lastSequence = 0;
  private lastOpened = 0;
  private status: Connection = 'connecting';

  private readonly channelName: string;

  /** `build` is the frontend build whose tabs share the channels; tests pass another one. */
  constructor(
    private readonly receiver: Receiver,
    build = frontendBuild,
  ) {
    this.channelName = channelName(build);
    this.connectChannel();
    globalThis.window?.addEventListener('pagehide', this.hide);
    globalThis.window?.addEventListener('pageshow', this.show);
  }

  join() {
    if (this.active || this.disposed) {
      return;
    }

    this.active = true;

    if (!this.paused) {
      this.elect();
    }
  }

  leave() {
    if (this.leader) {
      this.closeStream();
      this.setStatus('reconnecting');
    }

    this.active = false;
    this.release();
    this.lastLeader = this.lastSequence = this.lastOpened = 0;
    this.receiver.status('connecting', false);
  }

  announceSessionChange() {
    this.send({ kind: 'session', reason: 'changed' });
  }

  restartStream() {
    if (this.election && this.leader) {
      this.closeStream();
      clearTimeout(this.retry);
      this.retryDelay = 1000;
      this.open(this.election);
    }
  }

  dispose() {
    this.disposed = true;
    this.leave();
    this.disconnectChannel();
    globalThis.window?.removeEventListener('pagehide', this.hide);
    globalThis.window?.removeEventListener('pageshow', this.show);
  }

  private hide = () => {
    this.pageVisit++;
    this.paused = true;

    if (this.leader) {
      this.closeStream();
      this.setStatus('reconnecting');
    }

    this.release();
    this.disconnectChannel();
    this.lastOpened = 0;
  };

  private show = async () => {
    if (!this.paused || this.disposed) {
      return;
    }

    const visit = ++this.pageVisit;

    this.connectChannel();
    await this.receiver.session('changed');

    if (this.disposed || this.pageVisit !== visit) {
      return;
    }

    this.paused = false;

    if (this.active) {
      this.elect();
    }
  };

  private connectChannel() {
    if (this.channel) {
      return;
    }

    try {
      const channel = new BroadcastChannel<Notice>(this.channelName);

      this.channel = channel;
      channel.onmessage = (notice) => {
        if (this.channel === channel) {
          this.receive(notice);
        }
      };
    } catch {
      this.unavailable();
    }
  }

  private disconnectChannel() {
    const channel = this.channel;

    this.channel = undefined;

    if (channel) {
      channel.onmessage = null;
      void channel.close().catch(() => undefined);
    }
  }

  private elect() {
    if (!this.channel) {
      this.unavailable();

      return;
    }

    if (this.election) {
      return;
    }

    let channel: BroadcastChannel | undefined;

    try {
      channel = new BroadcastChannel(`${this.channelName}-election`);
      const elector = createLeaderElection(channel);
      const election = { channel, elector };

      this.election = election;
      elector.onduplicate = () => {
        if (this.election === election) {
          this.release();
          this.receiver.status('reconnecting', false);
          this.retry = setTimeout(() => this.elect(), 250 + Math.random() * 500);
        }
      };
      this.send({ kind: 'hello' });
      void elector
        .awaitLeadership()
        .then(() => {
          if (this.election === election && elector.isLeader) {
            this.leader = Math.max(performance.timeOrigin + performance.now(), this.lastLeader + 1);
            this.sequence = this.opened = 0;
            this.retryDelay = 1000;
            this.open(election);
          }
        })
        .catch(() => {
          if (this.election === election) {
            this.unavailable();
          }
        });
    } catch {
      void channel?.close().catch(() => undefined);
      this.unavailable();
    }
  }

  private release() {
    this.closeStream();
    clearTimeout(this.retry);
    const election = this.election;

    this.election = undefined;
    this.leader = 0;

    if (election) {
      void election.elector
        .die()
        .catch(() => undefined)
        .then(() => election.channel.close())
        .catch(() => undefined);
    }
  }

  private closeStream() {
    const stream = this.stream;

    this.stream = undefined;
    stream?.close();
  }

  private open(election: Election) {
    if (this.election !== election || this.stream) {
      return;
    }

    let stream: EventsStream;

    try {
      stream = this.receiver.openEvents();
    } catch {
      this.unavailable();

      return;
    }

    this.stream = stream;
    this.setStatus('connecting');
    stream.onopen = () => {
      if (this.stream === stream) {
        this.retryDelay = 1000;
        this.opened++;
        this.setStatus('connected', true);
      }
    };
    stream.onerror = () => {
      if (this.stream === stream) {
        if (stream.readyState === stream.CLOSED) {
          void this.streamEnded(election);
        } else {
          this.setStatus('reconnecting');
        }
      }
    };
    stream.addEventListener('session', () => {
      if (this.stream === stream) {
        void this.streamEnded(election);
      }
    });
    stream.addEventListener('snapshot', (event) => {
      if (this.stream === stream) {
        const revision = this.receiver.snapshot((event as MessageEvent<string>).data);

        if (revision !== undefined) {
          this.publishInvalidation('snapshot', revision);
        }
      }
    });

    for (const area of invalidationAreas.filter((name) => name !== 'snapshot')) {
      stream.addEventListener(area, (event) => {
        if (this.stream === stream) {
          const revision = revisionOf((event as MessageEvent<string>).data);

          this.receiver.invalidate(area, revision);
          this.publishInvalidation(area, revision);
        }
      });
    }
  }

  private async streamEnded(election: Election) {
    this.closeStream();
    this.setStatus('reconnecting');
    this.send({ kind: 'session', reason: 'ended' });
    await this.receiver.session('ended');

    if (this.election === election && !this.stream) {
      this.retry = setTimeout(() => this.open(election), this.retryDelay);
      this.retryDelay = Math.min(this.retryDelay * 2, 30000);
    }
  }

  private setStatus(status: Connection, reconnected = false) {
    this.status = status;
    this.receiver.status(status, reconnected);
    this.publishStatus();
  }

  private publishStatus() {
    this.send({ kind: 'status', leader: this.leader, sequence: ++this.sequence, status: this.status, opened: this.opened });
  }

  private publishInvalidation(area: Invalidation, revision?: number) {
    if (this.leader) {
      this.send({ kind: 'invalidate', leader: this.leader, sequence: ++this.sequence, area, revision });
    }
  }

  private receive(notice: Notice) {
    if (notice?.kind === 'session' && (notice.reason === 'changed' || notice.reason === 'ended')) {
      void this.receiver.session(notice.reason);

      return;
    }

    if (notice?.kind === 'hello' && this.leader) {
      this.publishStatus();

      return;
    }

    if (!this.active || this.leader || (notice?.kind !== 'status' && notice?.kind !== 'invalidate')) {
      return;
    }

    if (
      !Number.isFinite(notice.leader) ||
      !Number.isSafeInteger(notice.sequence) ||
      notice.leader < this.lastLeader ||
      (notice.leader === this.lastLeader && notice.sequence <= this.lastSequence)
    ) {
      return;
    }

    if (notice.leader !== this.lastLeader) {
      this.lastOpened = 0;
    }

    this.lastLeader = notice.leader;
    this.lastSequence = notice.sequence;

    if (
      notice.kind === 'status' &&
      ['connecting', 'connected', 'reconnecting'].includes(notice.status) &&
      Number.isSafeInteger(notice.opened)
    ) {
      const reconnected = notice.status === 'connected' && notice.opened > this.lastOpened;

      this.lastOpened = notice.opened;
      this.receiver.status(notice.status, reconnected);
    } else if (notice.kind === 'invalidate' && (invalidationAreas as readonly string[]).includes(notice.area)) {
      this.receiver.invalidate(notice.area, Number.isSafeInteger(notice.revision) ? notice.revision : undefined);
    }
  }

  private send(notice: Notice) {
    const channel = this.channel;

    void channel?.postMessage(notice).catch(() => {
      if (this.channel === channel) {
        this.unavailable();
      }
    });
  }

  private unavailable() {
    this.release();
    this.disconnectChannel();

    if (this.active) {
      this.receiver.status('disconnected', false);
    }
  }
}
