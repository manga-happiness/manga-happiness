import { Component, DestroyRef, ElementRef, afterNextRender, inject, input, output, viewChild, viewChildren } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { ReaderFit, ReaderImage } from '../../../core/api/reader.models.js';

/** Images requested ahead of the visible one in online readings. */
export const ONLINE_AHEAD = 3;
/** Downloaded images are requested about two screens ahead and one behind. */
export const LOOKAHEAD_SCREENS = 2;

/**
 * Images the vertical strip needs: the visible ones and those within the lookahead, nearest
 * first. Online readings stop three images after the last visible one.
 */
export function verticalWindow(visible: readonly number[], near: readonly number[], total: number, online: boolean): number[] {
  if (total === 0) {
    return [];
  }

  const first = visible.length ? Math.min(...visible) : 0;
  const last = visible.length ? Math.max(...visible) : 0;
  const wanted = new Set<number>();

  for (let index = first; index <= last; index++) {
    wanted.add(index);
  }

  if (online) {
    for (let index = last + 1; index <= last + ONLINE_AHEAD && index < total; index++) {
      wanted.add(index);
    }

    if (first > 0) {
      wanted.add(first - 1);
    }
  } else {
    near.forEach((index) => wanted.add(index));
  }

  return [...wanted].filter((index) => index >= 0 && index < total);
}

/**
 * Vertical mode: every image of the chapter stacked in one continuous scroll with no gap, so split
 * parts join. Images load only near the visible area; known sizes reserve their space and the
 * browser keeps the scroll anchored while others load.
 */
@Component({
  selector: 'app-vertical-viewer',
  imports: [TranslatePipe],
  templateUrl: './vertical-viewer.html',
  styleUrl: './vertical-viewer.scss',
})
export class VerticalViewer {
  readonly images = input.required<readonly ReaderImage[]>();
  readonly sizes = input<readonly ({ width: number; height: number } | null)[]>([]);
  readonly sources = input<ReadonlyMap<number, string>>(new Map());
  readonly online = input(false);
  readonly fit = input<ReaderFit>('width');
  /** Image to anchor at creation and while visibility is being measured. */
  readonly start = input(0);
  readonly want = output<number[]>();
  readonly position = output<number>();
  readonly measured = output<{ index: number; width: number; height: number }>();
  readonly failed = output<number>();
  /** The real end of the strip is on screen and its last image loaded. */
  readonly reachedEnd = output<void>();
  private readonly strip = viewChild.required<ElementRef<HTMLElement>>('strip');
  private readonly figures = viewChildren<ElementRef<HTMLElement>>('figure');
  private readonly visible = new Set<number>();
  private readonly near = new Set<number>();
  private observers: IntersectionObserver[] = [];
  private frame = 0;
  private lastLoaded = false;

  constructor() {
    afterNextRender(() => {
      this.observe();
      this.scrollToImage(this.start());
      this.emitWindow();
    });
    inject(DestroyRef).onDestroy(() => {
      this.observers.forEach((observer) => observer.disconnect());
      cancelAnimationFrame(this.frame);
    });
  }

  /** Scrolls one viewport; returns false when already at that end of the chapter. */
  scrollPage(forward: boolean): boolean {
    const element = this.strip().nativeElement;
    const atEnd = forward ? element.scrollTop + element.clientHeight >= element.scrollHeight - 2 : element.scrollTop <= 1;

    if (atEnd) {
      return false;
    }

    element.scrollBy({ top: (forward ? 1 : -1) * element.clientHeight * 0.9, behavior: 'smooth' });

    return true;
  }

  /**
   * Moves from [current], the image of the counter, to the adjacent one. Near the bottom, where the
   * strip cannot scroll further, the counter still advances over the images already in view.
   * Forward from the last image scrolls on to the real end of the strip; backward from the first
   * image returns to its top. Returns false when already at that end of the chapter.
   */
  stepImage(forward: boolean, current: number): boolean {
    const element = this.strip().nativeElement;
    const target = current + (forward ? 1 : -1);

    if (target >= 0 && target < this.images().length) {
      this.scrollToImage(target);
      this.position.emit(target);

      return true;
    }

    if (forward) {
      return this.scrollPage(true);
    }

    if (element.scrollTop > 1) {
      element.scrollTop = 0;

      return true;
    }

    return false;
  }

  scrollToImage(index: number) {
    const figure = this.figures()[index]?.nativeElement;

    if (figure) {
      this.strip().nativeElement.scrollTop = figure.offsetTop;
    }
  }

  protected aspect(index: number): string | null {
    const size = this.sizes()[index];

    return size ? `${size.width} / ${size.height}` : null;
  }

  protected loaded(index: number, image: HTMLImageElement) {
    this.measured.emit({ index, width: image.naturalWidth, height: image.naturalHeight });

    if (index === this.images().length - 1) {
      this.lastLoaded = true;
      requestAnimationFrame(() => this.checkEnd());
    }
  }

  protected scrolled() {
    cancelAnimationFrame(this.frame);
    this.frame = requestAnimationFrame(() => {
      const current = this.currentIndex();

      if (current >= 0) {
        this.position.emit(current);
      }

      this.checkEnd();
    });
  }

  /** The image the counter shows: the first one whose bottom is below the top of the strip. */
  private currentIndex(): number {
    const top = this.strip().nativeElement.getBoundingClientRect().top;

    return this.figures().findIndex((figure) => figure.nativeElement.getBoundingClientRect().bottom > top + 1);
  }

  private checkEnd() {
    const element = this.strip().nativeElement;

    if (this.lastLoaded && this.images().length > 0 && element.scrollTop + element.clientHeight >= element.scrollHeight - 2) {
      this.reachedEnd.emit();
    }
  }

  private observe() {
    const root = this.strip().nativeElement;
    const track = (target: Set<number>) => (entries: IntersectionObserverEntry[]) => {
      for (const entry of entries) {
        const index = Number((entry.target as HTMLElement).dataset['index']);

        if (entry.isIntersecting) {
          target.add(index);
        } else {
          target.delete(index);
        }
      }

      this.emitWindow();
    };
    const visible = new IntersectionObserver(track(this.visible), { root });
    const near = new IntersectionObserver(track(this.near), { root, rootMargin: `${LOOKAHEAD_SCREENS * 100}% 0px ${100}% 0px` });

    for (const figure of this.figures()) {
      visible.observe(figure.nativeElement);
      near.observe(figure.nativeElement);
    }

    this.observers = [visible, near];
  }

  private emitWindow() {
    const visible = this.visible.size > 0 ? [...this.visible] : [this.start()];

    this.want.emit(verticalWindow(visible, [...this.near], this.images().length, this.online()));
  }
}
