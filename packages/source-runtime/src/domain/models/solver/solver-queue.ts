import type { SolverTicket } from './solver-ticket.js';
import { SOLVER_QUEUE_MAX_LIMIT } from './solver-queue-max-limit.js';

interface Pending {
  ticket: SolverTicket;
  sequence: number;
  grant(release: () => void): void;
  dispose(): void;
}

/**
 * Global admission for automatic challenge resolutions shared by every source of a process.
 * At most `limit` resolutions run at once; when a slot frees, the oldest interactive wait is
 * served before any background wait. A granted resolution is never interrupted by a later one,
 * and aborted waits leave the queue without consuming a slot.
 */
export class SolverQueue {
  private active = 0;
  private sequence = 0;
  private pending: Pending[] = [];
  private current: number;
  private configuredState = false;

  constructor(limit = 1) {
    this.current = SolverQueue.check(limit);
  }

  get limit(): number {
    return this.current;
  }

  /** True once a limit was explicitly applied after construction. */
  get configured(): boolean {
    return this.configuredState;
  }

  get running(): number {
    return this.active;
  }

  get waiting(): number {
    return this.pending.length;
  }

  /** Applies a new limit without interrupting running resolutions. */
  setLimit(limit: number): void {
    this.current = SolverQueue.check(limit);
    this.configuredState = true;
    this.drain();
  }

  acquire(ticket: SolverTicket): Promise<() => void> {
    if (ticket.signal?.aborted) {
      return Promise.reject(ticket.signal.reason);
    }

    return new Promise((resolve, reject) => {
      const abort = () => {
        const index = this.pending.indexOf(entry);

        if (index < 0) {
          return;
        }

        this.pending.splice(index, 1);
        reject(ticket.signal?.reason);
      };
      const entry: Pending = {
        ticket,
        sequence: this.sequence++,
        grant: (release) => {
          entry.dispose();
          resolve(release);
        },
        dispose: () => ticket.signal?.removeEventListener('abort', abort),
      };

      this.pending.push(entry);
      ticket.signal?.addEventListener('abort', abort, { once: true });
      this.drain();
    });
  }

  private drain(): void {
    while (this.active < this.current && this.pending.length) {
      const next = this.next();

      this.pending.splice(this.pending.indexOf(next), 1);
      this.active++;
      let released = false;

      next.grant(() => {
        if (released) {
          return;
        }

        released = true;
        this.active--;
        this.drain();
      });
    }
  }

  private next(): Pending {
    let chosen: Pending | undefined;

    for (const entry of this.pending) {
      const interactive = entry.ticket.priority() === 'interactive';

      if (!chosen) {
        chosen = entry;
      } else if (interactive && chosen.ticket.priority() !== 'interactive') {
        chosen = entry;
      } else if (interactive === (chosen.ticket.priority() === 'interactive') && entry.sequence < chosen.sequence) {
        chosen = entry;
      }
    }

    return chosen!;
  }

  private static check(limit: number): number {
    if (!Number.isSafeInteger(limit) || limit < 1 || limit > SOLVER_QUEUE_MAX_LIMIT) {
      throw new RangeError(`Solver concurrency must be an integer between 1 and ${SOLVER_QUEUE_MAX_LIMIT}`);
    }

    return limit;
  }
}
