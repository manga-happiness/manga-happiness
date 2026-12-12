import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { RuntimeApi } from '../api/runtime-api.js';
import type { RuntimeCompatibility } from '../api/runtime.models.js';
import { AuthSession } from '../auth/auth-session.js';

/** Route of the blocking page shown while the source runner is another version. */
export const RUNTIME_INCOMPATIBLE_PATH = 'runtime-incompatible';
const RUNTIME_INCOMPATIBLE_URL = `/${RUNTIME_INCOMPATIBLE_PATH}`;

/** How often the compatibility is checked again while it is not confirmed. */
export const COMPATIBILITY_INTERVAL_MS = 10_000;

/**
 * Owner of the runner compatibility, checked once per page load. A runner of another version is a
 * critical failure: every screen is replaced by the blocking page until a compatible runner
 * answers, then the user returns to the screen they were on. Checks repeat only while the answer
 * is not settled (incompatible, or the backend could not answer); once the runner is compatible,
 * stopped (it starts on demand) or merely unreachable nothing is polled until the next reload. An
 * unreachable or stopped runner never blocks.
 */
@Injectable({ providedIn: 'root' })
export class RunnerCompatibility {
  private readonly api = inject(RuntimeApi);
  private readonly router = inject(Router);
  private readonly state = signal<RuntimeCompatibility | null>(null);
  private readonly checkingState = signal(false);
  private first: Promise<void> | undefined;
  private timer: ReturnType<typeof setInterval> | undefined;
  private request = 0;
  /** Internal URL the user was on when the block started; never an external destination. */
  private returnUrl: string | undefined;

  /** True while the runner is another version. */
  readonly blocked = computed(() => this.state()?.state === 'INCOMPATIBLE');
  /** Typed reason of the incompatibility, for the blocking page. */
  readonly code = computed(() => (this.blocked() ? (this.state()?.code ?? null) : null));
  readonly checking = this.checkingState.asReadonly();

  constructor() {
    // Checked after authentication only: sign-in and setup never depend on the runner.
    const stop = inject(AuthSession).onSessionEnd(() => this.reset());

    inject(DestroyRef).onDestroy(() => {
      stop();
      this.stopPolling();
    });
  }

  /** Forgets the answer so the next sign-in checks again. */
  private reset() {
    this.request++;
    this.stopPolling();
    this.first = undefined;
    this.state.set(null);
    this.checkingState.set(false);
    this.returnUrl = undefined;
  }

  /** Resolves after the first check after sign-in. */
  ready(): Promise<void> {
    this.first ??= this.check();

    return this.first;
  }

  /** Checks again now; a failed request keeps the last known state. */
  async check(): Promise<void> {
    const request = ++this.request;

    this.checkingState.set(true);

    try {
      const value = await this.api.compatibility();

      if (request !== this.request) {
        return;
      }

      this.state.set(value);
      this.follow();
    } catch {
      /* The backend itself is unreachable: the connection indicator reports it. */
    } finally {
      if (request === this.request) {
        this.checkingState.set(false);
        this.schedule();
      }
    }
  }

  /** Keeps polling only while incompatible or still unanswered; a settled answer stops it. */
  private schedule() {
    const state = this.state()?.state;
    const settled = state === 'COMPATIBLE' || state === 'STOPPED' || state === 'UNAVAILABLE';

    if (settled) {
      this.stopPolling();
    } else {
      this.timer ??= setInterval(() => void this.check(), COMPATIBILITY_INTERVAL_MS);
    }
  }

  private stopPolling() {
    if (this.timer) {
      clearInterval(this.timer);
    }

    this.timer = undefined;
  }

  /** Moves into the blocking page when the runner turns incompatible and back when it recovers. */
  private follow() {
    const url = this.router.url;
    const onBlockingPage = url.split(/[?#]/)[0] === RUNTIME_INCOMPATIBLE_URL;

    if (this.blocked() && !onBlockingPage) {
      this.returnUrl = url.startsWith('/') && !url.startsWith('//') ? url : undefined;
      void this.router.navigateByUrl(RUNTIME_INCOMPATIBLE_URL, { replaceUrl: true });
    } else if (!this.blocked() && onBlockingPage) {
      const destination = this.returnUrl ?? '/my-library';

      this.returnUrl = undefined;
      void this.router.navigateByUrl(destination, { replaceUrl: true });
    }
  }

  /** Remembers the screen requested while blocked, so recovery leads there. */
  remember(url: string) {
    if (url.startsWith('/') && !url.startsWith('//') && url !== RUNTIME_INCOMPATIBLE_URL) {
      this.returnUrl = url;
    }
  }
}
