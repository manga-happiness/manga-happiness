import { HttpContext, HttpErrorResponse } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { AUTH_STATUS_CHECK, AuthApi } from '../api/auth-api.js';
import type { CurrentUser, Role } from '../api/auth.models.js';
import { roleIncludes } from '../api/auth.models.js';

/** `unknown` until the first check of this page load. */
export type AuthStatus = 'unknown' | 'setup-required' | 'anonymous' | 'authenticated';

export const LOGIN_PATH = 'login';
export const SETUP_PATH = 'setup';
const publicPaths = new Set([`/${LOGIN_PATH}`, `/${SETUP_PATH}`]);

/** Internal paths only: never an external, protocol-relative or sign-in destination. */
export function internalUrl(url: string | null | undefined): string | undefined {
  if (!url || !url.startsWith('/') || url.startsWith('//') || url.includes('\\')) {
    return undefined;
  }

  return publicPaths.has(url.split(/[?#]/)[0]!) ? undefined : url;
}

/**
 * Owner of the signed-in user. The backend is the authority: the role is read from `api/me` and
 * read again when a request is refused, so the interface follows role changes. When the session
 * ends (logout, expiry, disabled user) every registered owner releases its state, the events
 * stream and any desktop, and the login screen is shown keeping the internal screen to return to.
 */
@Injectable({ providedIn: 'root' })
export class AuthSession {
  private readonly api = inject(AuthApi);
  private readonly router = inject(Router);
  private readonly userState = signal<CurrentUser | null>(null);
  private readonly statusState = signal<AuthStatus>('unknown');
  private readonly noticeState = signal<string | null>(null);
  private readonly noticeParamsState = signal<Record<string, unknown> | undefined>(undefined);
  private readonly endListeners = new Set<() => void>();
  private readonly authorizationListeners = new Set<() => void>();
  private readonly announcementListeners = new Set<() => void>();
  private verification = 0;
  private latestCheck: Promise<AuthStatus> | undefined;
  private checking: Promise<AuthStatus> | undefined;
  private recovering: Promise<void> | undefined;
  private refreshing: Promise<void> | undefined;
  private returnUrl: string | undefined;

  readonly currentUser = this.userState.asReadonly();
  readonly status = this.statusState.asReadonly();
  readonly role = computed(() => this.userState()?.role ?? null);
  readonly authenticated = computed(() => this.statusState() === 'authenticated');
  /** Translation key of a message for the next screen (for example a route the role cannot open). */
  readonly notice = this.noticeState.asReadonly();
  /** Interpolation parameters of the notice. */
  readonly noticeParams = this.noticeParamsState.asReadonly();

  hasRole(required: Role) {
    return this.authenticated() && roleIncludes(this.role(), required);
  }

  /** Resolves with the latest session check, starting one if needed. */
  ready(): Promise<AuthStatus> {
    return this.latestCheck ?? this.recheck();
  }

  /** Checks setup and the current user again, sharing any check already in progress. */
  recheck(): Promise<AuthStatus> {
    if (this.checking && this.checking === this.latestCheck) {
      return this.checking;
    }

    const check = this.readStatus()
      .then((result) => {
        if (this.latestCheck !== check) {
          return this.ready();
        }

        if (typeof result === 'string') {
          this.end(result);
        } else {
          this.accept(result);
        }

        return this.statusState();
      })
      .finally(() => {
        if (this.checking === check) {
          this.checking = undefined;
        }
      });

    this.checking = this.latestCheck = check;

    return check;
  }

  private async readStatus(): Promise<'setup-required' | 'anonymous' | CurrentUser> {
    const context = new HttpContext().set(AUTH_STATUS_CHECK, true);

    try {
      if ((await this.api.setupStatus(context)).required) {
        return 'setup-required';
      }

      return await this.api.me(context);
    } catch (error) {
      const body: unknown = error instanceof HttpErrorResponse ? error.error : null;

      if (body && typeof body === 'object' && 'code' in body && body.code === 'SETUP_REQUIRED') {
        return 'setup-required';
      }

      return 'anonymous';
    }
  }

  /** Accepts the user returned by a successful sign-in or setup. */
  signedIn(user: CurrentUser) {
    this.latestCheck = Promise.resolve('authenticated');
    this.accept(user, true);
    this.announce();
  }

  /** Checks the cookie in this tab before acting on a cross-tab or SSE session notice. */
  async revalidateEventsSession(sessionChanged: boolean) {
    const verification = ++this.verification;
    const latestCheck = this.latestCheck;
    const wasAuthenticated = this.authenticated();
    const stillCurrent = () => verification === this.verification && latestCheck === this.latestCheck;

    try {
      const user = await this.api.me(new HttpContext().set(AUTH_STATUS_CHECK, true));

      if (!stillCurrent()) {
        return;
      }

      this.latestCheck = Promise.resolve('authenticated');
      this.accept(user, sessionChanged);

      if (!wasAuthenticated && publicPaths.has(this.router.url.split(/[?#]/)[0]!)) {
        await this.router.navigateByUrl(this.takeReturnUrl(), { replaceUrl: true });
      }
    } catch (error) {
      if (!stillCurrent() || !(error instanceof HttpErrorResponse)) {
        return;
      }

      const status = error.error?.code === 'SETUP_REQUIRED' ? 'setup-required' : error.status === 401 ? 'anonymous' : undefined;

      if (status) {
        this.latestCheck = Promise.resolve(status);
        this.end(status);
        await this.showAuthentication(status, this.router.url);
      }
    }
  }

  /** Reads the role again, e.g. after a refused request; concurrent calls are coalesced. */
  refresh(): Promise<void> {
    if (!this.authenticated()) {
      return Promise.resolve();
    }

    const latestCheck = this.latestCheck;

    this.refreshing ??= this.api
      .me()
      .then((user) => {
        if (this.authenticated() && this.latestCheck === latestCheck) {
          this.accept(user);
        }
      })
      .catch(() => undefined)
      .finally(() => {
        this.refreshing = undefined;
      });

    return this.refreshing;
  }

  async logout() {
    const confirmed = await this.api.logout().then(
      () => true,
      () => false,
    );

    this.leave(confirmed);
  }

  /**
   * The server already ended this session (the user ended it from the account screen): the same as
   * logging out, without asking the server again.
   */
  signedOut() {
    this.leave(true);
  }

  private leave(announced: boolean) {
    this.latestCheck = Promise.resolve('anonymous');
    this.end('anonymous');

    if (announced) {
      this.announce();
    }

    void this.router.navigateByUrl(`/${LOGIN_PATH}`, { replaceUrl: true });
  }

  /** The API reported an expired session. */
  expire(currentUrl = this.router.url) {
    return this.recover(currentUrl);
  }

  /** The API reported that first-run setup is required. */
  requireSetup() {
    return this.recover(this.router.url);
  }

  private recover(currentUrl: string): Promise<void> {
    this.recovering ??= this.recheck()
      .then(async (status) => {
        if (status === 'authenticated' || status !== this.statusState()) {
          return;
        }

        await this.showAuthentication(status, currentUrl);
      })
      .finally(() => {
        this.recovering = undefined;
      });

    return this.recovering;
  }

  private async showAuthentication(status: AuthStatus, currentUrl: string) {
    this.remember(currentUrl);
    const target = `/${status === 'setup-required' ? SETUP_PATH : LOGIN_PATH}`;
    const navigation = this.router.currentNavigation();
    const destination = navigation ? this.router.serializeUrl(navigation.finalUrl ?? navigation.extractedUrl) : this.router.url;

    if (destination.split(/[?#]/)[0] !== target) {
      await this.router.navigateByUrl(target, { replaceUrl: true });
    }
  }

  /** Remembers the internal screen requested while signed out. */
  remember(url: string) {
    const internal = internalUrl(url);

    if (internal) {
      this.returnUrl = internal;
    }
  }

  /** The screen to show after sign-in: the one requested before, or the library. */
  takeReturnUrl() {
    const url = this.returnUrl ?? '/my-library';

    this.returnUrl = undefined;

    return url;
  }

  /** Registers cleanup that runs whenever the session ends; returns the unregistration. */
  onSessionEnd(listener: () => void): () => void {
    this.endListeners.add(listener);

    return () => this.endListeners.delete(listener);
  }

  onAuthorizationChange(listener: () => void): () => void {
    this.authorizationListeners.add(listener);

    return () => this.authorizationListeners.delete(listener);
  }

  onSessionAnnouncement(listener: () => void): () => void {
    this.announcementListeners.add(listener);

    return () => this.announcementListeners.delete(listener);
  }

  private announce() {
    for (const listener of this.announcementListeners) {
      listener();
    }
  }

  showNotice(key: string, params?: Record<string, unknown>) {
    this.noticeState.set(key);
    this.noticeParamsState.set(params);
  }

  clearNotice() {
    this.noticeState.set(null);
    this.noticeParamsState.set(undefined);
  }

  private accept(user: CurrentUser, renewed = false) {
    const previous = this.userState();

    this.userState.set(user);
    this.statusState.set('authenticated');

    if (previous && previous.id !== user.id) {
      for (const listener of [...this.endListeners]) {
        listener();
      }
    }

    if (renewed || previous?.id !== user.id || previous.role !== user.role) {
      this.notifyAuthorization();
    }
  }

  private end(status: AuthStatus) {
    const ended = this.statusState() === 'authenticated';

    this.userState.set(null);
    this.statusState.set(status);
    this.clearNotice();

    if (ended) {
      for (const listener of [...this.endListeners]) {
        listener();
      }

      this.notifyAuthorization();
    }
  }

  private notifyAuthorization() {
    for (const listener of [...this.authorizationListeners]) {
      listener();
    }
  }
}
