import type { Clock } from '../../application/ports/clock.js';
import type { HttpRequest } from '../../domain/models/http/http-request.js';

type Priority = NonNullable<HttpRequest['priority']>;

/** While both classes wait for a start turn, at most this many turns in a row go to `interactive`. */
const INTERACTIVE_TURNS = 3;

function abortable<T>(promise: Promise<T>, signal: AbortSignal): Promise<T> {
  signal.throwIfAborted();

  return new Promise((resolve, reject) => {
    const abort = () => reject(signal.reason);

    signal.addEventListener('abort', abort, { once: true });
    promise.then(resolve, reject).finally(() => signal.removeEventListener('abort', abort));
  });
}

function other(priority: Priority): Priority {
  return priority === 'interactive' ? 'background' : 'interactive';
}

/**
 * Concurrency slots and start spacing of one origin, with two classes. A free slot goes to whoever
 * arrives; when both classes wait, `interactive` goes first, but `background` keeps one request in
 * flight (alternating on a single slot) and gets a start turn after at most `INTERACTIVE_TURNS`
 * interactive ones, so downloads and checks never stop for reading. With one class only, requests
 * are served in arrival order.
 */
export class RequestGate {
  private active: Record<Priority, number> = { interactive: 0, background: 0 };
  private slots: Record<Priority, Array<() => void>> = { interactive: [], background: [] };
  private starts: Record<Priority, Array<() => void>> = { interactive: [], background: [] };
  private interactiveTurns = 0;
  private nextStart = 0;
  private pacing = false;

  constructor(
    private concurrency: number,
    private rate: number,
    private clock: Clock,
  ) {}

  async acquire(signal: AbortSignal, priority: Priority = 'background'): Promise<() => void> {
    signal.throwIfAborted();
    let released = false;
    const release = () => {
      if (!released) {
        released = true;
        this.free(priority);
      }
    };

    if (this.active.interactive + this.active.background >= this.concurrency) {
      let granted = false;
      let wake!: () => void;
      const waiting = new Promise<void>((resolve) => {
        wake = () => {
          granted = true;
          resolve();
        };
        this.slots[priority].push(wake);
      });

      try {
        await abortable(waiting, signal);
      } catch (error) {
        this.slots[priority] = this.slots[priority].filter((item) => item !== wake);

        if (granted) {
          release();
        }

        throw error;
      }
    } else {
      this.active[priority]++;
    }

    try {
      await this.start(signal, priority);

      return release;
    } catch (error) {
      release();

      throw error;
    }
  }

  /** Hands a released slot straight to the class whose turn it is, or returns it to the pool. */
  private free(priority: Priority): void {
    this.active[priority]--;
    const interactive = this.slots.interactive.length > 0;
    const background = this.slots.background.length > 0;
    let next: Priority | undefined;

    if (interactive && background) {
      if (this.concurrency === 1) {
        next = other(priority);
      } else {
        next = this.active.background === 0 ? 'background' : 'interactive';
      }
    } else if (interactive) {
      next = 'interactive';
    } else if (background) {
      next = 'background';
    }

    if (next) {
      this.active[next]++;
      this.slots[next].shift()!();
    }
  }

  private async start(signal: AbortSignal, priority: Priority): Promise<void> {
    let wake!: () => void;
    const turn = new Promise<void>((resolve) => {
      wake = resolve;
      this.starts[priority].push(wake);
    });

    void this.pace();

    try {
      await abortable(turn, signal);
    } catch (error) {
      this.starts[priority] = this.starts[priority].filter((item) => item !== wake);

      throw error;
    }
  }

  /** Gives start turns one at a time, spaced by the rate, choosing the class of each turn when it comes. */
  private async pace(): Promise<void> {
    if (this.pacing) {
      return;
    }

    this.pacing = true;

    try {
      while (this.starts.interactive.length > 0 || this.starts.background.length > 0) {
        const delay = this.nextStart - this.clock.now();

        if (delay > 0) {
          await this.clock.sleep(delay);
          continue;
        }

        const interactive = this.starts.interactive.length > 0;
        const background = this.starts.background.length > 0;
        let next: Priority;

        if (interactive && background) {
          next = this.interactiveTurns < INTERACTIVE_TURNS ? 'interactive' : 'background';
        } else {
          next = interactive ? 'interactive' : 'background';
        }

        this.interactiveTurns = next === 'interactive' && background ? this.interactiveTurns + 1 : 0;
        this.nextStart = this.clock.now() + 1000 / this.rate;
        this.starts[next].shift()!();
      }
    } finally {
      this.pacing = false;
    }
  }
}
