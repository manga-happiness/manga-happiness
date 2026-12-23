import {
  LucideBlocks,
  LucideBell,
  LucideChevronDown,
  LucideChevronRight,
  LucideCircleUser,
  LucideDownload,
  LucideEllipsis,
  LucideFileUp,
  LucideHistory,
  LucideLibraryBig,
  LucideLibrary,
  LucideLogOut,
  LucideRefreshCwOff,
  LucideScrollText,
  LucideSettings,
  LucideShieldAlert,
  LucideSlidersHorizontal,
  LucideUsers,
  LucideTags,
  LucideTag,
  LucideX,
} from '@lucide/angular';
import { NgTemplateOutlet } from '@angular/common';
import { Component, computed, DestroyRef, DOCUMENT, effect, ElementRef, inject, signal, untracked, viewChild } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import {
  NavigationCancel,
  NavigationEnd,
  NavigationError,
  ResolveEnd,
  Router,
  RouterLink,
  RouterLinkActive,
  RouterOutlet,
} from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { filter, map } from 'rxjs';
import { AuthSession } from '../core/auth/auth-session.js';
import { MANGA_ORIGIN_PARAM, fromServerLibrary } from '../core/library/manga-route.js';
import { Language } from '../core/localization/language.js';
import { RunnerCompatibility } from '../core/runtime-status/runner-compatibility.js';
import { RuntimeStatus } from '../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../core/source-availability/source-availability.js';
import { UiNumber } from '../shared/presentation/ui-number.js';
import { ConfirmDialog } from '../shared/ui/confirm-dialog/confirm-dialog.js';

declare const MANGA_BUILD_VERSION: string | undefined;

/**
 * Application shell: navigation filtered by the signed-in role, the current user with access to
 * the account, the preferences and sign-out, connection state and the routed workspace. Signed out (login and
 * setup) only the routed screen is shown.
 */
@Component({
  selector: 'app-root',
  imports: [
    LucideBell,
    LucideTags,
    LucideTag,
    LucideBlocks,
    LucideChevronDown,
    LucideChevronRight,
    LucideCircleUser,
    LucideDownload,
    LucideEllipsis,
    LucideFileUp,
    LucideHistory,
    LucideLibraryBig,
    LucideLibrary,
    LucideLogOut,
    LucideRefreshCwOff,
    LucideSettings,
    LucideShieldAlert,
    LucideSlidersHorizontal,
    LucideScrollText,
    LucideUsers,
    LucideX,
    NgTemplateOutlet,
    ConfirmDialog,
    TranslatePipe,
    UiNumber,
    RouterOutlet,
    RouterLink,
    RouterLinkActive,
  ],
  templateUrl: './shell.html',
  styleUrl: './shell.scss',
})
export class Shell {
  private readonly router = inject(Router);
  private readonly moreDialog = viewChild<ElementRef<HTMLDialogElement>>('moreDialog');
  private readonly moreVisible = signal(false);
  protected readonly auth = inject(AuthSession);
  private readonly buildRef = typeof MANGA_BUILD_VERSION === 'string' ? MANGA_BUILD_VERSION : 'dev';
  private readonly isCommitBuild = /^[a-f\d]{7,64}$/i.test(this.buildRef);
  protected readonly repositoryUrl = 'https://github.com/manga-happiness/manga-happiness/';
  protected readonly buildVersion = this.isCommitBuild ? this.buildRef.slice(0, 7) : this.buildRef;
  protected readonly buildVersionUrl =
    this.buildRef === 'dev'
      ? null
      : `${this.repositoryUrl}${this.isCommitBuild ? 'commit/' : 'releases/tag/'}${encodeURIComponent(this.buildRef)}`;
  protected readonly language = inject(Language);
  protected readonly runtime = inject(RuntimeStatus);
  protected readonly sources = inject(SourceAvailability);
  /** While the runner is another version, navigation is hidden: only signing out remains. */
  protected readonly compatibility = inject(RunnerCompatibility);
  protected readonly curator = computed(() => this.auth.hasRole('curator'));
  protected readonly admin = computed(() => this.auth.hasRole('admin'));
  protected readonly menuOpen = signal(false);
  protected readonly moreOpen = this.moreVisible.asReadonly();
  protected readonly signingOut = signal(false);
  /**
   * On dedicated manga pages the library they were opened from stays selected: "Biblioteca do servidor"
   * with `?from=server-library`, otherwise "Minha biblioteca".
   */
  private readonly currentUrl = toSignal(
    this.router.events.pipe(
      filter((event) => event instanceof NavigationEnd),
      map((event) => event.urlAfterRedirects),
    ),
    { initialValue: this.router.url },
  );
  private readonly mangaOrigin = computed(() => this.originOf(this.currentUrl()));
  protected readonly historyRoute = computed(
    () => this.router.parseUrl(this.currentUrl()).root.children['primary']?.segments[0]?.path === 'history',
  );
  protected readonly catalogMangaRoute = computed(() => this.currentUrl().startsWith('/search/'));
  protected readonly personalMangaRoute = computed(() => this.mangaOrigin() === 'personal');
  protected readonly serverMangaRoute = computed(() => this.mangaOrigin() === 'server');
  /**
   * The full-screen reader renders without navigation, top bar or footer. It is decided when the
   * route is resolved, before the reader is activated, so the shell chrome never flashes around it.
   */
  protected readonly readerRoute = toSignal(
    this.router.events.pipe(
      filter(
        (event) =>
          event instanceof ResolveEnd ||
          event instanceof NavigationEnd ||
          event instanceof NavigationCancel ||
          event instanceof NavigationError,
      ),
      map((event) => (event instanceof ResolveEnd ? event.urlAfterRedirects : this.router.url).startsWith('/read/')),
    ),
    { initialValue: this.router.url.startsWith('/read/') },
  );

  constructor() {
    // Same width as `$mobile` in src/styles/_breakpoints.scss.
    const mobile = inject(DOCUMENT).defaultView?.matchMedia?.('(max-width: 760px)');

    if (mobile) {
      const closeOnDesktop = () => {
        if (!mobile.matches) {
          this.closeMore();
        }
      };

      mobile.addEventListener('change', closeOnDesktop);
      inject(DestroyRef).onDestroy(() => mobile.removeEventListener('change', closeOnDesktop));
    }

    // Everything that reads the API starts after sign-in, so login and setup work without the
    // runner and never read a preference.
    effect(() => {
      if (this.auth.authenticated()) {
        untracked(() => {
          void this.language.initialize();
          void this.compatibility.ready();
          void this.runtime.initialize();
        });
      } else {
        untracked(() => this.menuOpen.set(false));
      }
    });
    // The saved language is read from the backend: when it was unreachable after sign-in, read
    // it again as soon as the event connection reopens instead of keeping the browser language.
    effect(() => {
      if (this.runtime.connection() === 'connection.connected') {
        untracked(() => {
          if (this.language.loadError()) {
            void this.language.initialize();
          }
        });
      }
    });
    effect(() => {
      if (!this.auth.authenticated() || this.compatibility.blocked() || this.readerRoute()) {
        untracked(() => this.closeMore());
      }
    });
    // A notice (such as a screen the role cannot open) belongs to the screen that follows it.
    let notified = false;

    this.router.events.pipe(filter((event) => event instanceof NavigationEnd)).subscribe(() => {
      this.closeMore();

      if (!this.auth.notice()) {
        notified = false;
      } else if (notified) {
        this.auth.clearNotice();
        notified = false;
      } else {
        notified = true;
      }
    });
  }

  protected toggleMenu() {
    this.menuOpen.update((open) => !open);
  }

  protected closeMenu() {
    this.menuOpen.set(false);
  }

  protected openMore() {
    const dialog = this.moreDialog()?.nativeElement;

    if (dialog && !dialog.open) {
      this.closeMenu();
      dialog.showModal();
      this.moreVisible.set(true);
    }
  }

  protected closeMore() {
    this.moreDialog()?.nativeElement.close();
    this.moreVisible.set(false);
  }

  protected syncMoreState() {
    this.moreVisible.set(this.moreDialog()?.nativeElement.open ?? false);
  }

  protected async logout() {
    if (this.signingOut()) {
      return;
    }

    this.signingOut.set(true);
    this.menuOpen.set(false);

    try {
      await this.auth.logout();
    } finally {
      this.signingOut.set(false);
    }
  }

  private originOf(url: string): 'personal' | 'server' | null {
    if (!url.startsWith('/manga/')) {
      return null;
    }

    return fromServerLibrary(this.router.parseUrl(url).queryParamMap.get(MANGA_ORIGIN_PARAM)) ? 'server' : 'personal';
  }
}
