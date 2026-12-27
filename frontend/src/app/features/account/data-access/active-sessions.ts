import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { AccountSecurityApi } from '../../../core/api/account-security-api.js';
import type { ActiveSession } from '../../../core/api/account-security.models.js';
import { errorCode, errorMessage } from '../../../core/api/api-errors.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';

/** The current session first, then the most recently used. */
const byUse = (a: ActiveSession, b: ActiveSession) => Number(b.current) - Number(a.current) || b.lastUsedAt - a.lastUsedAt;

/**
 * The signed-in user's own active sessions on the account screen. Ending one or every other session
 * asks for confirmation first; ending the current one signs out here, as logging out does.
 */
@Injectable()
export class ActiveSessions {
  private readonly api = inject(AccountSecurityApi);
  private readonly auth = inject(AuthSession);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly sessionsState = signal<ActiveSession[]>([]);
  private readonly loadedState = signal(false);
  private readonly loadErrorState = signal('');
  private readonly busyState = signal<string | null>(null);
  private readonly errorState = signal('');
  private readonly statusState = signal('');
  private query = 0;

  readonly sessions = this.sessionsState.asReadonly();
  readonly loaded = this.loadedState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();
  /** Id of the session being ended, or `others` while ending every other one. */
  readonly busy = this.busyState.asReadonly();
  /** Translation key of the last failed change. */
  readonly error = this.errorState.asReadonly();
  /** Translation key of the last successful change. */
  readonly status = this.statusState.asReadonly();
  readonly others = computed(() => this.sessionsState().filter((session) => !session.current).length);

  async load() {
    const query = ++this.query;

    try {
      const sessions = await this.api.sessions();

      if (query !== this.query) {
        return;
      }

      this.sessionsState.set([...sessions].sort(byUse));
      this.loadedState.set(true);
      this.loadErrorState.set('');
    } catch (error) {
      if (query === this.query) {
        this.loadErrorState.set(errorMessage(error));
      }
    }
  }

  /** Resolves true when the session ended. */
  async end(session: ActiveSession): Promise<boolean> {
    if (this.busyState()) {
      return false;
    }

    const accepted = await this.confirmation.ask(
      session.current
        ? {
            header: 'account.sessions.endCurrentConfirm.header',
            message: 'account.sessions.endCurrentConfirm.message',
            accept: 'account.sessions.endConfirm.accept',
            reject: 'common.cancel',
            destructive: true,
          }
        : {
            header: 'account.sessions.endConfirm.header',
            message: 'account.sessions.endConfirm.message',
            accept: 'account.sessions.endConfirm.accept',
            reject: 'common.cancel',
            destructive: true,
          },
      this.destroyRef,
    );

    if (!accepted) {
      return false;
    }

    return this.change(session.id, async () => {
      try {
        await this.api.endSession(session.id);
      } catch (error) {
        if (errorCode(error) === 'SESSION_NOT_FOUND') {
          // It already ended elsewhere: the list follows the server.
          void this.load();
        }

        throw error;
      }

      if (session.current) {
        this.auth.signedOut();

        return '';
      }

      this.sessionsState.update((sessions) => sessions.filter((s) => s.id !== session.id));

      return 'account.sessions.ended';
    });
  }

  /** Resolves true when every other session ended; the current one continues. */
  async endOthers(): Promise<boolean> {
    if (this.busyState() || this.others() === 0) {
      return false;
    }

    const accepted = await this.confirmation.ask(
      {
        header: 'account.sessions.endOthersConfirm.header',
        message: 'account.sessions.endOthersConfirm.message',
        accept: 'account.sessions.endOthersConfirm.accept',
        reject: 'common.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (!accepted) {
      return false;
    }

    return this.change('others', async () => {
      await this.api.endOtherSessions();
      this.sessionsState.update((sessions) => sessions.filter((s) => s.current));

      return 'account.sessions.othersEnded';
    });
  }

  private async change(id: string, operation: () => Promise<string>) {
    this.busyState.set(id);
    this.errorState.set('');
    this.statusState.set('');

    try {
      this.statusState.set(await operation());

      return true;
    } catch (error) {
      this.errorState.set(errorMessage(error));

      return false;
    } finally {
      this.busyState.set(null);
    }
  }
}
