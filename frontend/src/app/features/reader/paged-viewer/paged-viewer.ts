import Panzoom from '@panzoom/panzoom';
import type { PanzoomObject } from '@panzoom/panzoom';
import {
  Component,
  DestroyRef,
  ElementRef,
  afterNextRender,
  effect,
  inject,
  input,
  output,
  signal,
  untracked,
  viewChild,
} from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { ReaderFit } from '../../../core/api/reader.models.js';

export const ZOOM_STEP = 0.25;
export const MAX_ZOOM = 5;

/** Next manual zoom level; it multiplies the active fit and never goes below it. */
export function nextZoom(current: number, direction: 1 | -1): number {
  return Math.min(MAX_ZOOM, Math.max(1, Math.round((current + direction * ZOOM_STEP) * 100) / 100));
}

/**
 * Paged mode: one screen of one or two images in display order (already mirrored for Japanese
 * direction), the neighbour screens preloaded out of sight. Fit to width takes the full width and
 * scrolls vertically; fit to screen keeps every image whole. Manual zoom and pan (controls, keys,
 * wheel with a modifier, pinch and double tap) multiply the fit and reset on every screen change.
 */
@Component({
  selector: 'app-paged-viewer',
  imports: [TranslatePipe],
  templateUrl: './paged-viewer.html',
  styleUrl: './paged-viewer.scss',
})
export class PagedViewer {
  /** Image indexes of the screen, left to right. */
  readonly screen = input.required<readonly number[]>();
  readonly preload = input<readonly number[]>([]);
  readonly sources = input<ReadonlyMap<number, string>>(new Map());
  readonly fit = input<ReaderFit>('screen');
  readonly total = input(0);
  readonly measured = output<{ index: number; width: number; height: number }>();
  readonly failed = output<number>();
  protected readonly zoom = signal(1);
  private readonly stage = viewChild.required<ElementRef<HTMLElement>>('stage');
  private readonly viewport = viewChild.required<ElementRef<HTMLElement>>('viewport');
  private panzoom: PanzoomObject | undefined;

  constructor() {
    afterNextRender(() => {
      this.panzoom = Panzoom(this.stage().nativeElement, {
        minScale: 1,
        maxScale: MAX_ZOOM,
        step: ZOOM_STEP,
        panOnlyWhenZoomed: true,
        touchAction: 'pan-y',
        cursor: 'default',
      });
      this.stage().nativeElement.addEventListener('panzoomchange', this.track);
    });
    inject(DestroyRef).onDestroy(() => {
      this.stage().nativeElement.removeEventListener('panzoomchange', this.track);
      this.panzoom?.destroy();
    });
    // A new screen or fit starts at the fit again.
    effect(() => {
      this.screen();
      this.fit();
      untracked(() => this.reset());
    });
  }

  zoomIn() {
    this.apply(nextZoom(this.zoom(), 1));
  }

  zoomOut() {
    this.apply(nextZoom(this.zoom(), -1));
  }

  reset() {
    this.zoom.set(1);
    this.panzoom?.reset({ animate: false });
    this.viewport().nativeElement.scrollTop = 0;
  }

  protected wheel(event: WheelEvent) {
    if (event.ctrlKey || event.metaKey) {
      event.preventDefault();
      this.panzoom?.zoomWithWheel(event);
    }
  }

  /** Double tap or double click zooms in, and back to the fit when zoomed. */
  protected toggleZoom(event: MouseEvent) {
    if (this.zoom() > 1) {
      this.reset();
    } else {
      this.panzoom?.zoomToPoint(2, { clientX: event.clientX, clientY: event.clientY });
    }
  }

  protected loaded(index: number, image: HTMLImageElement) {
    this.measured.emit({ index, width: image.naturalWidth, height: image.naturalHeight });
  }

  private apply(scale: number) {
    if (scale <= 1) {
      this.reset();

      return;
    }

    this.panzoom?.zoom(scale, { animate: true });
  }

  private readonly track = (event: Event) => {
    const scale = (event as CustomEvent<{ scale: number }>).detail?.scale;

    if (typeof scale === 'number') {
      this.zoom.set(scale);
    }
  };
}
