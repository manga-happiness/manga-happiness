import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { MihonApi } from '../../../core/api/mihon-api.js';
import type { MihonKind, MihonSession, MihonTargetChoice, MihonWork } from '../../../core/api/mihon.models.js';

export type MihonStep = 'upload' | 'converting' | 'review' | 'applying' | 'report';

const STEP_OF: Record<MihonSession['state'], MihonStep> = {
  CONVERTING: 'converting',
  REVIEW: 'review',
  APPLYING: 'applying',
  REPORTED: 'report',
};

/** The step a session is in; without a session the import opens on the upload step. */
export const mihonStep = (session: MihonSession | null): MihonStep => (session ? STEP_OF[session.state] : 'upload');

/** Works that still need a destination or a decision before the confirmation. */
export const pendingWorks = (works: readonly MihonWork[]) => works.filter((work) => work.state === 'PENDING');

const POLL_MILLIS = 1000;

/**
 * The caller's Mihon import of one kind on its screen: the durable session (reloaded from the server,
 * so closing the browser resumes it), the polling while identities convert or works apply, and the
 * review actions. Every answer is guarded by an operation token so a late response never replaces a
 * newer one; polling stops when the screen goes away. Errors are translation keys.
 */
@Injectable()
export class MihonImportSession {
  private readonly api = inject(MihonApi);
  private kindValue: MihonKind = 'personal';

  private readonly sessionState = signal<MihonSession | null>(null);
  private readonly loadedState = signal(false);
  private readonly busyState = signal(false);
  private readonly errorState = signal<string | null>(null);

  readonly session = this.sessionState.asReadonly();
  readonly loaded = this.loadedState.asReadonly();
  readonly busy = this.busyState.asReadonly();
  readonly error = this.errorState.asReadonly();
  readonly step = computed<MihonStep>(() => mihonStep(this.sessionState()));
  readonly pending = computed(() => pendingWorks(this.sessionState()?.works ?? []));
  readonly ignoredTotal = computed(() => Object.values(this.sessionState()?.ignored ?? {}).reduce((sum, value) => sum + value, 0));

  private operation = 0;
  private poll: ReturnType<typeof setTimeout> | undefined;
  private destroyed = false;

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      clearTimeout(this.poll);
    });
  }

  get kind(): MihonKind {
    return this.kindValue;
  }

  async load(kind: MihonKind) {
    this.kindValue = kind;
    await this.run(() => this.api.current(kind), { busy: false });
    this.loadedState.set(true);
  }

  start(file: Blob) {
    return this.run(() => this.api.start(this.kindValue, file));
  }

  choose(work: MihonWork, target: MihonTargetChoice) {
    return this.withSession((id) => this.api.choose(this.kindValue, id, work.key, target));
  }

  skip(work: MihonWork, skipped: boolean) {
    return this.withSession((id) => this.api.skip(this.kindValue, id, work.key, skipped));
  }

  skipLink(work: MihonWork, provider: string, skipped: boolean) {
    return this.withSession((id) => this.api.skipLink(id, work.key, provider, skipped));
  }

  resolve() {
    return this.withSession((id) => this.api.resolve(this.kindValue, id));
  }

  confirm() {
    return this.withSession((id) => this.api.confirm(this.kindValue, id));
  }

  validateCredential(provider: string) {
    return this.withSession((id) => this.api.validateCredential(id, provider));
  }

  acceptCredential(provider: string) {
    return this.withSession((id) => this.api.acceptCredential(id, provider));
  }

  applyPendingLinks() {
    return this.withSession((id) => this.api.applyPendingLinks(id));
  }

  /** Installs an offer the server session suggested; the caller then converts again once it is ready. */
  async install(offerId: string): Promise<boolean> {
    const id = this.sessionState()?.id;

    if (!id) return false;
    this.busyState.set(true);
    this.errorState.set(null);

    try {
      await this.api.install(id, offerId);

      return true;
    } catch (error) {
      this.errorState.set(errorMessage(error));

      return false;
    } finally {
      this.busyState.set(false);
    }
  }

  async discard(analysisOnly = false) {
    const id = this.sessionState()?.id;

    if (!id || this.busyState()) return;
    const token = ++this.operation;

    clearTimeout(this.poll);
    this.busyState.set(true);
    this.errorState.set(null);

    try {
      await this.api.discard(this.kindValue, id, analysisOnly);

      if (token === this.operation && !this.destroyed) {
        this.sessionState.set(null);
      }
    } catch (error) {
      if (token === this.operation && !this.destroyed) {
        this.errorState.set(errorMessage(error));

        if (analysisOnly) {
          try {
            const latest = await this.api.current(this.kindValue);

            if (token === this.operation && !this.destroyed) this.sessionState.set(latest);
          } catch {
            // Keep the cancellation error. Polling can recover a transient failure.
          }

          if (token === this.operation) this.schedule();
        }
      }
    } finally {
      if (token === this.operation) this.busyState.set(false);
    }
  }

  private withSession(call: (id: string) => Promise<MihonSession>) {
    const id = this.sessionState()?.id;

    return id ? this.run(() => call(id)) : Promise.resolve();
  }

  private async run(call: () => Promise<MihonSession | null>, options = { busy: true }) {
    const token = ++this.operation;

    if (options.busy) this.busyState.set(true);
    this.errorState.set(null);

    try {
      const session = await call();

      if (token === this.operation && !this.destroyed) {
        this.sessionState.set(session);
        this.schedule();
      }
    } catch (error) {
      if (token === this.operation) this.errorState.set(errorMessage(error));
    } finally {
      if (token === this.operation) this.busyState.set(false);
    }
  }

  /** Follows the session while it converts or applies, until it reaches review or the report. */
  private schedule() {
    clearTimeout(this.poll);
    const session = this.sessionState();

    if (this.destroyed || !session || (session.state !== 'CONVERTING' && session.state !== 'APPLYING')) return;
    this.poll = setTimeout(() => {
      const token = this.operation;

      void this.api
        .session(this.kindValue, session.id)
        .then((next) => {
          if (token === this.operation && !this.destroyed) {
            this.sessionState.set(next);
            this.schedule();
          }
        })
        .catch((error: unknown) => {
          if (token === this.operation && !this.destroyed) this.errorState.set(errorMessage(error));
        });
    }, POLL_MILLIS);
  }
}
