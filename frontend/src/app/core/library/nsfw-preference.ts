import { Injectable, inject, signal } from '@angular/core';
import type { Signal } from '@angular/core';
import { NsfwApi } from '../api/nsfw-api.js';
import { AuthSession } from '../auth/auth-session.js';

/** The NSFW switch of one list: it follows the preference once loaded, until the user changes it. */
export interface NsfwListToggle {
  readonly hide: Signal<boolean>;
  set(hide: boolean): void;
}

/**
 * Whether the signed-in user's lists start hiding NSFW works, and whether the user's OPDS feeds hide
 * them. The server keeps both preferences; this owner loads them once per session and every list
 * initializes its own toggle from the first. Until they load, or when they cannot load, both hide
 * NSFW works, as for a new account.
 */
@Injectable({ providedIn: 'root' })
export class NsfwPreference {
  private readonly api = inject(NsfwApi);
  private readonly hideState = signal(true);
  private readonly hideOpdsState = signal(true);
  private loading: Promise<boolean> | undefined;
  private session = 0;
  readonly hide = this.hideState.asReadonly();
  /** "Ocultar NSFW no OPDS". */
  readonly hideOpds = this.hideOpdsState.asReadonly();

  constructor() {
    inject(AuthSession, { optional: true })?.onSessionEnd(() => {
      this.session++;
      this.loading = undefined;
      this.hideState.set(true);
      this.hideOpdsState.set(true);
    });
  }

  /** A switch for a list filtered in the browser, started from the preference. */
  listToggle(): NsfwListToggle {
    const state = signal(this.hide());
    let chosen = false;

    void this.load().then((hide) => {
      if (!chosen) state.set(hide);
    });

    return {
      hide: state.asReadonly(),
      set: (hide) => {
        chosen = true;
        state.set(hide);
      },
    };
  }

  /** The user's preference, read from the server once per session; resolves `true` when it cannot be read. */
  load(): Promise<boolean> {
    if (!this.loading) {
      const session = this.session;

      this.loading = this.api.preference().then(
        (value) => {
          if (session === this.session) {
            this.hideState.set(value.hideNsfw);
            this.hideOpdsState.set(value.hideNsfwOpds ?? true);
          }

          return value.hideNsfw;
        },
        () => {
          if (session === this.session) {
            this.loading = undefined;
          }

          return true;
        },
      );
    }

    return this.loading;
  }

  /**
   * The preferences a "Preferências" page just saved: lists opened from now on start from them. Only
   * the preferences the page named change.
   */
  confirm(saved: { hideNsfw?: boolean; hideNsfwOpds?: boolean }): void {
    if (saved.hideNsfw !== undefined) {
      this.hideState.set(saved.hideNsfw);
      this.loading = Promise.resolve(saved.hideNsfw);
    }

    if (saved.hideNsfwOpds !== undefined) {
      this.hideOpdsState.set(saved.hideNsfwOpds);
    }
  }
}
