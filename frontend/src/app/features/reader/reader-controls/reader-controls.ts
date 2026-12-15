import {
  LucideArrowLeft,
  LucideMaximize,
  LucideMinimize,
  LucideMoveHorizontal,
  LucideRotateCcw,
  LucideScan,
  LucideSkipBack,
  LucideSkipForward,
  LucideSlidersHorizontal,
  LucideStepBack,
  LucideStepForward,
  LucideZoomIn,
  LucideZoomOut,
} from '@lucide/angular';
import { Component, computed, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { ReaderDirection, ReaderDisplayMode, ReaderFit } from '../../../core/api/reader.models.js';

export type ReaderCommand =
  | 'back'
  | 'previousPage'
  | 'nextPage'
  | 'previousChapter'
  | 'nextChapter'
  | 'toggleFit'
  | 'zoomIn'
  | 'zoomOut'
  | 'zoomReset'
  | 'fullscreen'
  | 'preferences';

/** One arrow of the navigation group: what it does, its translated name key and availability. */
export interface NavigationControl {
  command: ReaderCommand;
  label: string;
  enabled: boolean;
}

/** The four arrows from left to right; `mirrored` swaps forward and back for right-to-left pages. */
export function navigationControls(
  mirrored: boolean,
  available: { previousChapter: boolean; nextChapter: boolean; previousPage: boolean; nextPage: boolean },
) {
  const control = (command: 'previousChapter' | 'nextChapter' | 'previousPage' | 'nextPage'): NavigationControl => ({
    command,
    label: `reader.controls.${command}`,
    enabled: available[command],
  });
  const [outerLeft, innerLeft, innerRight, outerRight] = mirrored
    ? [control('nextChapter'), control('nextPage'), control('previousPage'), control('previousChapter')]
    : [control('previousChapter'), control('previousPage'), control('nextPage'), control('nextChapter')];

  return { outerLeft, innerLeft, innerRight, outerRight };
}

/**
 * The reader's hidden bars: back with the work and chapter names on top; below, the position
 * between the page controls with the chapter controls at the ends of that group, then fit, zoom,
 * fullscreen and the preferences pop-up. The navigation group never splits when the bar wraps.
 * In paged right-to-left reading the arrows follow the reading direction like the side taps and
 * arrow keys: the left ones go forward and the right ones go back. Every control has a
 * translated accessible name and a visible focus; the bars stay reachable by keyboard while shown.
 */
@Component({
  selector: 'app-reader-controls',
  imports: [
    LucideArrowLeft,
    LucideMaximize,
    LucideMinimize,
    LucideMoveHorizontal,
    LucideRotateCcw,
    LucideScan,
    LucideSkipBack,
    LucideSkipForward,
    LucideSlidersHorizontal,
    LucideStepBack,
    LucideStepForward,
    LucideZoomIn,
    LucideZoomOut,
    TranslatePipe,
  ],
  templateUrl: './reader-controls.html',
  styleUrl: './reader-controls.scss',
})
export class ReaderControls {
  readonly visible = input(false);
  readonly work = input('');
  readonly chapter = input('');
  /** 1-based first image of the current screen. */
  readonly position = input(1);
  readonly total = input(0);
  readonly mode = input<ReaderDisplayMode>('paged');
  readonly direction = input<ReaderDirection>('ltr');
  readonly fit = input<ReaderFit>('screen');
  readonly fullscreen = input(false);
  readonly fullscreenAvailable = input(true);
  readonly hasPrevious = input(false);
  readonly hasNext = input(false);
  readonly hasPreviousPage = input(false);
  readonly hasNextPage = input(false);
  readonly requested = output<ReaderCommand>();
  protected readonly navigation = computed(() =>
    navigationControls(this.mode() === 'paged' && this.direction() === 'rtl', {
      previousChapter: this.hasPrevious(),
      nextChapter: this.hasNext(),
      previousPage: this.hasPreviousPage(),
      nextPage: this.hasNextPage(),
    }),
  );
  /** The pointer is over a bar: keep it shown. */
  readonly hovering = output<boolean>();

  protected run(command: ReaderCommand, event: Event) {
    event.stopPropagation();
    this.requested.emit(command);
  }
}
