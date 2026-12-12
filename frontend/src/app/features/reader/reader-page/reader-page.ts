import { LucideArrowLeft } from '@lucide/angular';
import { DOCUMENT } from '@angular/common';
import { Component, DestroyRef, ElementRef, computed, effect, inject, linkedSignal, signal, untracked, viewChild } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { map } from 'rxjs';
import { ReaderApi } from '../../../core/api/reader-api.js';
import type { ChapterIdentity, ReaderChapterRef } from '../../../core/api/reader.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { MANGA_ORIGIN_PARAM, fromServerLibrary, mangaOriginParams, mangaRoute } from '../../../core/library/manga-route.js';
import { readerRoute } from '../../../core/reader/reader-route.js';
import { ChapterTransition } from '../chapter-transition/chapter-transition.js';
import type { TransitionKind } from '../chapter-transition/chapter-transition.js';
import { ReaderSession } from '../data-access/reader-session.js';
import { ReadingRecorder } from '../data-access/reading-recorder.js';
import { PagedViewer } from '../paged-viewer/paged-viewer.js';
import { ReaderControls } from '../reader-controls/reader-controls.js';
import type { ReaderCommand } from '../reader-controls/reader-controls.js';
import { keyAction, swipeAction, zoneAction, zoneAt } from '../reader-input.js';
import type { ReaderAction } from '../reader-input.js';
import { displayOrder, layout, screenOf } from '../reader-layout.js';
import { ReaderPreferencesDialog } from '../reader-preferences-dialog/reader-preferences-dialog.js';
import { positionOf } from '../reading-position.js';
import { VerificationNotice } from '../verification-notice/verification-notice.js';
import { VerticalViewer } from '../vertical-viewer/vertical-viewer.js';

/** Idle time after which the desktop controls hide again. */
export const CONTROLS_IDLE_MS = 2500;
/** Height of the top and bottom regions that reveal the controls on desktop. */
export const REVEAL_EDGE_PX = 88;

/**
 * The full-screen reader at `/read/:sourceId/:mangaId/:chapterId` (`?image=` is the 1-based
 * position, which wins over the saved progress). The screen actually displayed with its images
 * loaded is saved as the user's position, and displaying the end completes the chapter; opening,
 * preloading and failed images never do. Only the images are visible; the controls appear near the top or bottom edge with a
 * mouse, or on a center tap. Side clicks, taps, swipes and arrows turn screens following the
 * direction; Escape leaves fullscreen first and then the reader. Leaving releases the session,
 * its transfers and object URLs, every listener and the fullscreen it entered.
 */
@Component({
  selector: 'app-reader-page',
  imports: [
    LucideArrowLeft,
    TranslatePipe,
    ChapterTransition,
    PagedViewer,
    ReaderControls,
    ReaderPreferencesDialog,
    VerificationNotice,
    VerticalViewer,
  ],
  providers: [ReaderSession, ReadingRecorder],
  templateUrl: './reader-page.html',
  styleUrl: './reader-page.scss',
  // Pointer input belongs to the whole reader surface; every control keeps its own keyboard access.
  host: {
    '(click)': 'surfaceClick($event)',
    '(pointerdown)': 'pointerDown($event)',
    '(pointerup)': 'pointerUp($event)',
    '(pointermove)': 'pointerMove($event)',
    '(document:keydown)': 'key($event)',
    '(document:fullscreenchange)': 'fullscreenChanged()',
    '(document:visibilitychange)': 'visibilityChanged()',
    '(window:pagehide)': 'pageHidden()',
  },
})
export class ReaderPage {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly document = inject(DOCUMENT);
  private readonly readerApi = inject(ReaderApi);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly auth = inject(AuthSession);
  protected readonly session = inject(ReaderSession);
  private readonly recorder = inject(ReadingRecorder);
  protected readonly curator = computed(() => this.auth.hasRole('curator'));
  /** 0-based image the current screen starts at; every visit starts where the session resolved. */
  protected readonly position = linkedSignal({ source: this.session.start, computation: (start) => start.index });
  protected readonly controls = signal(false);
  protected readonly transition = signal<TransitionKind | null>(null);
  protected readonly preferencesOpen = signal(false);
  protected readonly fullscreen = signal(false);
  protected readonly fullscreenAvailable = !!this.document.fullscreenEnabled;
  protected readonly start = computed(() => this.session.start().index);
  private readonly vertical = viewChild(VerticalViewer);
  private readonly paged = viewChild(PagedViewer);
  private readonly params = toSignal(this.route.paramMap.pipe(map((params) => params)));
  private hovering = false;
  private hideTimer: ReturnType<typeof setTimeout> | undefined;
  private urlTimer: ReturnType<typeof setTimeout> | undefined;
  private pointer: { x: number; y: number; type: string } | undefined;
  private swiped = false;
  private enteredFullscreen = false;

  protected readonly chapter = this.session.chapter;
  protected readonly options = this.session.options;
  protected readonly screens = computed(
    () =>
      layout(
        this.session.sizes().map((size) => size ?? {}),
        this.options(),
        0,
      ).screens,
  );
  protected readonly current = computed(() => screenOf(this.screens(), this.position()));
  protected readonly display = computed(() => displayOrder(this.screens()[this.current()] ?? [], this.options().direction));
  protected readonly adjacent = computed(() => {
    const screens = this.screens();
    const current = this.current();

    return [...(screens[current + 1] ?? []), ...(screens[current - 1] ?? [])];
  });

  constructor() {
    effect(() => {
      const params = this.params();
      const sourceId = params?.get('sourceId');
      const mangaId = params?.get('mangaId');
      const chapterId = params?.get('chapterId');

      if (sourceId && mangaId && chapterId) {
        untracked(() => this.openChapter({ sourceId, mangaId, chapterId }));
      }
    });
    // Paged mode asks for the current screen first, then its neighbours.
    effect(() => {
      if (this.session.status() !== 'ready' || this.options().mode !== 'paged') {
        return;
      }

      const screens = this.screens();
      const current = this.current();

      untracked(() => this.session.want([...(screens[current] ?? []), ...this.adjacent()]));
    });
    // The displayed screen is the saved position; displaying the last paged screen completes the chapter.
    effect(() => {
      const chapter = this.chapter();
      const start = this.session.start();

      if (this.session.status() !== 'ready' || !chapter || start.visit === 0) {
        return;
      }

      untracked(() => this.recorder.begin(start.visit, chapter.chapter, chapter.progress));

      const loaded = this.session.loaded();
      const failed = this.session.failed();
      const paged = this.options().mode === 'paged';
      const shown = paged ? (this.screens()[this.current()] ?? []) : [this.position()];

      if (!shown.length || !shown.every((index) => loaded.has(index) && !failed.has(index))) {
        return;
      }

      const last = paged && this.current() === this.screens().length - 1;

      untracked(() => {
        this.recorder.displayed(positionOf(chapter.images, Math.min(...shown)));

        if (last) {
          void this.recorder.complete();
        }
      });
    });
    // The position is kept in the address so a reload opens the same image.
    effect(() => {
      const image = this.position() + 1;

      if (!this.chapter()) {
        return;
      }

      untracked(() => {
        clearTimeout(this.urlTimer);
        this.urlTimer = setTimeout(() => {
          void this.router.navigate([], {
            relativeTo: this.route,
            queryParams: { image },
            queryParamsHandling: 'merge',
            replaceUrl: true,
          });
        }, 300);
      });
    });
    // Leaving the reader, by navigation or by closing the page, runs the pending automatic removals.
    const unload = () => this.readerApi.closeOnUnload(this.document.defaultView?.navigator);

    this.document.defaultView?.addEventListener('pagehide', unload);
    inject(DestroyRef).onDestroy(() => {
      clearTimeout(this.hideTimer);
      clearTimeout(this.urlTimer);
      this.document.defaultView?.removeEventListener('pagehide', unload);
      void this.readerApi.close().catch(() => undefined);

      if (this.enteredFullscreen && this.document.fullscreenElement) {
        void this.document.exitFullscreen?.().catch(() => undefined);
      }
    });
  }

  protected openChapter(identity: ChapterIdentity) {
    const image = Number(this.route.snapshot.queryParamMap.get('image'));
    const requested = Number.isInteger(image) && image > 0 ? image - 1 : null;

    // The previous chapter's last displayed position is sent now, not when the next one loads.
    this.recorder.end();
    this.transition.set(null);
    void this.session.open(identity, requested);
  }

  /** Vertical mode reached the real end of the strip with every image loaded. */
  protected ended() {
    if (this.session.failed().size === 0) {
      void this.recorder.complete();
    }
  }

  protected visibilityChanged() {
    if (this.document.visibilityState === 'hidden') {
      this.recorder.flushOnHide();
    }
  }

  protected pageHidden() {
    this.recorder.flushOnHide();
  }

  protected act(action: ReaderAction) {
    switch (action) {
      case 'next':
        this.forward();
        break;
      case 'previous':
        this.backward();
        break;
      case 'toggle':
        this.controls.update((shown) => !shown);
        break;
      case 'zoomIn':
        this.paged()?.zoomIn();
        break;
      case 'zoomOut':
        this.paged()?.zoomOut();
        break;
      case 'zoomReset':
        this.paged()?.reset();
        break;
      case 'exit':
        this.escape();
        break;
    }
  }

  protected command(command: ReaderCommand) {
    const chapter = this.chapter();

    switch (command) {
      case 'back':
        this.leave();
        break;
      case 'previousChapter':
        this.openNeighbour(chapter?.previous);
        break;
      case 'nextChapter':
        this.openNeighbour(chapter?.next);
        break;
      case 'previousPage':
        this.step(false);
        break;
      case 'nextPage':
        this.step(true);
        break;
      case 'toggleFit':
        void this.session.customize({ fit: this.options().fit === 'width' ? 'screen' : 'width' });
        break;
      case 'fullscreen':
        void this.toggleFullscreen();
        break;
      case 'preferences':
        this.preferencesOpen.set(true);
        break;
      default:
        this.act(command);
    }
  }

  protected key(event: KeyboardEvent) {
    const target = event.target as HTMLElement | null;

    if (this.preferencesOpen() || event.defaultPrevented || event.altKey || (event.ctrlKey && event.key !== '0') || event.metaKey) {
      return;
    }

    if (target?.closest('input, select, textarea, [contenteditable="true"]')) {
      return;
    }

    // Buttons keep Space and Enter for themselves.
    if (target?.closest('button, a') && (event.key === ' ' || event.key === 'Enter')) {
      return;
    }

    const action = keyAction(event.key, this.options().mode, this.options().direction, event.shiftKey);

    if (action && (action !== 'zoomIn' && action !== 'zoomOut' && action !== 'zoomReset' ? true : this.options().mode === 'paged')) {
      event.preventDefault();
      this.act(action);
    }
  }

  protected pointerDown(event: PointerEvent) {
    this.pointer = { x: event.clientX, y: event.clientY, type: event.pointerType };
    this.swiped = false;
  }

  protected pointerUp(event: PointerEvent) {
    const start = this.pointer;

    this.pointer = undefined;

    if (!start || start.type === 'mouse') {
      return;
    }

    const action = swipeAction(event.clientX - start.x, event.clientY - start.y, this.options().mode, this.options().direction);

    if (action) {
      this.swiped = true;
      this.act(action);
    }
  }

  /** Side clicks and taps turn screens; the center toggles the controls. */
  protected surfaceClick(event: MouseEvent) {
    // Controls, overlays (transition, notices) and the pop-up handle their own clicks.
    if ((event.target as Element | null)?.closest?.('app-reader-controls, .overlay, .image-error, dialog, button, a, input, label')) {
      return;
    }

    if (this.swiped) {
      this.swiped = false;

      return;
    }

    const bounds = this.host.nativeElement.getBoundingClientRect();

    this.act(zoneAction(zoneAt(event.clientX - bounds.left, bounds.width), this.options().mode, this.options().direction));
  }

  /** Desktop: the controls appear while the mouse is near the top or bottom edge. */
  protected pointerMove(event: PointerEvent) {
    if (event.pointerType !== 'mouse') {
      return;
    }

    const height = this.host.nativeElement.clientHeight;

    if (event.clientY <= REVEAL_EDGE_PX || event.clientY >= height - REVEAL_EDGE_PX) {
      this.controls.set(true);
      this.scheduleHide();
    }
  }

  protected hover(inside: boolean) {
    this.hovering = inside;

    if (inside) {
      this.controls.set(true);
      clearTimeout(this.hideTimer);
    } else {
      this.scheduleHide();
    }
  }

  protected openNeighbour(target: ReaderChapterRef | null | undefined) {
    if (target?.origin) {
      void this.router.navigateByUrl(this.withOrigin(readerRoute(target)));
    }
  }

  protected leave() {
    const chapter = this.chapter();
    const identity = this.params();
    const sourceId = chapter?.chapter.sourceId ?? identity?.get('sourceId');
    const mangaId = chapter?.chapter.mangaId ?? identity?.get('mangaId');

    if (chapter?.work.libraryId && sourceId) {
      void this.router.navigateByUrl(this.withOrigin(mangaRoute(sourceId, chapter.work.libraryId)));
    } else if (sourceId && mangaId && this.curator()) {
      void this.router.navigate(['/search', sourceId, mangaId]);
    } else {
      void this.router.navigateByUrl('/my-library');
    }
  }

  /** The work page origin (`?from=server-library`) travels with the reader so leaving returns to it. */
  private withOrigin(path: string) {
    const tree = this.router.parseUrl(path);

    tree.queryParams = mangaOriginParams(fromServerLibrary(this.route.snapshot.queryParamMap.get(MANGA_ORIGIN_PARAM)));

    return tree;
  }

  protected stay() {
    this.transition.set(null);
  }

  protected fullscreenChanged() {
    this.fullscreen.set(!!this.document.fullscreenElement);
  }

  protected positionChanged(index: number) {
    if (index !== this.position()) {
      this.position.set(index);
    }
  }

  /**
   * The page controls: paged mode turns screens (double pages included) like the other inputs;
   * vertical mode jumps to the adjacent image of the counter and shows the end transition only from
   * the real end of the strip. Going back never opens the start transition.
   */
  private step(forward: boolean) {
    if (this.transition()) {
      if (forward) {
        this.forward();
      } else {
        this.backward();
      }

      return;
    }

    if (this.options().mode === 'vertical') {
      if (!this.vertical()?.stepImage(forward, this.position()) && forward) {
        this.transition.set('next');
      }

      return;
    }

    if (forward) {
      this.forward();
    } else if (this.current() > 0) {
      this.backward();
    }
  }

  private forward() {
    if (this.transition() === 'previous') {
      this.transition.set(null);

      return;
    }

    if (this.transition()) {
      return;
    }

    if (this.options().mode === 'vertical') {
      if (!this.vertical()?.scrollPage(true)) {
        this.transition.set('next');
      }

      return;
    }

    const screens = this.screens();
    const next = screens[this.current() + 1];

    if (next) {
      this.position.set(next[0]!);
    } else if (screens.length) {
      this.transition.set('next');
    }
  }

  private backward() {
    if (this.transition() === 'next') {
      this.transition.set(null);

      return;
    }

    if (this.transition()) {
      return;
    }

    if (this.options().mode === 'vertical') {
      if (!this.vertical()?.scrollPage(false)) {
        this.transition.set('previous');
      }

      return;
    }

    const previous = this.screens()[this.current() - 1];

    if (previous) {
      this.position.set(previous[0]!);
    } else if (this.screens().length) {
      this.transition.set('previous');
    }
  }

  private escape() {
    if (this.document.fullscreenElement) {
      void this.document.exitFullscreen?.().catch(() => undefined);

      return;
    }

    this.leave();
  }

  private async toggleFullscreen() {
    try {
      if (this.document.fullscreenElement) {
        await this.document.exitFullscreen();
      } else {
        await this.host.nativeElement.requestFullscreen();
        this.enteredFullscreen = true;
      }
    } catch {
      // Without fullscreen the reader still uses the whole viewport.
    }
  }

  private scheduleHide() {
    clearTimeout(this.hideTimer);
    this.hideTimer = setTimeout(() => {
      if (!this.hovering) {
        this.controls.set(false);
      }
    }, CONTROLS_IDLE_MS);
  }
}
