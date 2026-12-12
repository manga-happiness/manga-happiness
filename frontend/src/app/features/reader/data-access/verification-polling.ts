import type { ReaderVerification } from '../../../core/api/reader.models.js';

/** Verification states after which nothing changes by itself. */
export const TERMINAL_VERIFICATION_STATES = new Set(['RESOLVED', 'EXPIRED', 'CANCELLED', 'BROWSER_LOST']);

/** Polling interval of a verification notice. */
export const VERIFICATION_POLL_MS = 3000;

export interface VerificationPollingOptions {
  read: (id: string, signal: AbortSignal) => Promise<ReaderVerification>;
  onChange: (value: ReaderVerification) => void;
  /** Whether the page is visible; polling pauses while it is hidden. */
  visible: () => boolean;
  intervalMs?: number;
}

/**
 * Follows one verification while its notice is shown: every few seconds, only while the page is
 * visible, and never past a terminal state. It only reads the state; it never starts a new attempt.
 */
export class VerificationPolling {
  private timer: ReturnType<typeof setTimeout> | undefined;
  private controller: AbortController | undefined;
  private id: string | undefined;

  constructor(private readonly options: VerificationPollingOptions) {}

  start(id: string): void {
    this.stop();
    this.id = id;
    this.schedule();
  }

  /** Reads again right away (the page became visible). */
  wake(): void {
    if (this.id && !this.controller) {
      clearTimeout(this.timer);
      void this.tick();
    }
  }

  stop(): void {
    clearTimeout(this.timer);
    this.timer = undefined;
    this.controller?.abort();
    this.controller = undefined;
    this.id = undefined;
  }

  private schedule() {
    clearTimeout(this.timer);
    this.timer = setTimeout(() => void this.tick(), this.options.intervalMs ?? VERIFICATION_POLL_MS);
  }

  private async tick() {
    const id = this.id;

    if (!id) {
      return;
    }

    if (!this.options.visible()) {
      this.schedule();

      return;
    }

    const controller = new AbortController();

    this.controller = controller;

    try {
      const value = await this.options.read(id, controller.signal);

      if (this.id !== id || controller.signal.aborted) {
        return;
      }

      this.options.onChange(value);

      if (TERMINAL_VERIFICATION_STATES.has(value.state)) {
        this.stop();

        return;
      }
    } catch {
      // A failed read is tried again on the next tick.
    } finally {
      if (this.controller === controller) {
        this.controller = undefined;
      }
    }

    if (this.id === id) {
      this.schedule();
    }
  }
}

/** Whole minutes left before [expiresAt], never negative; null when unknown. */
export function remainingMinutes(expiresAt: number | null | undefined, now: number): number | null {
  if (!expiresAt) {
    return null;
  }

  return Math.max(0, Math.ceil((expiresAt - now) / 60_000));
}
