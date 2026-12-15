import type { ReaderDirection, ReaderDisplayMode } from '../../core/api/reader.models.js';
import { sideMovesForward } from './reader-layout.js';

// Input rules of the reader, following Komikku's tap zones and Komga's web reader keys: the left and
// right thirds turn screens (mirrored in Japanese direction), the center toggles the controls.

export type ReaderAction = 'previous' | 'next' | 'toggle' | 'zoomIn' | 'zoomOut' | 'zoomReset' | 'exit';
export type ReaderZone = 'left' | 'center' | 'right';

/** Horizontal swipes shorter than this, or more vertical than horizontal, do not turn screens. */
export const SWIPE_MIN_PX = 48;

export function zoneAt(x: number, width: number): ReaderZone {
  if (width <= 0) {
    return 'center';
  }

  const ratio = x / width;

  return ratio < 1 / 3 ? 'left' : ratio > 2 / 3 ? 'right' : 'center';
}

/** A click or tap in a zone. Vertical mode ignores direction: left goes back, right goes forward. */
export function zoneAction(zone: ReaderZone, mode: ReaderDisplayMode, direction: ReaderDirection): ReaderAction {
  if (zone === 'center') {
    return 'toggle';
  }

  const forward = mode === 'vertical' ? zone === 'right' : sideMovesForward(zone, direction);

  return forward ? 'next' : 'previous';
}

/** Keyboard: arrows (mirrored in paged Japanese direction), Space and PageDown, zoom keys and Escape. */
export function keyAction(key: string, mode: ReaderDisplayMode, direction: ReaderDirection, shift = false): ReaderAction | null {
  switch (key) {
    case 'ArrowRight':
      return zoneAction('right', mode, direction);
    case 'ArrowLeft':
      return zoneAction('left', mode, direction);
    case ' ':
    case 'Spacebar':
      return shift ? 'previous' : 'next';
    case 'PageDown':
      return 'next';
    case 'PageUp':
      return 'previous';
    case 'ArrowDown':
      return mode === 'vertical' ? null : 'next';
    case 'ArrowUp':
      return mode === 'vertical' ? null : 'previous';
    case '+':
    case '=':
      return 'zoomIn';
    case '-':
    case '_':
      return 'zoomOut';
    case '0':
      return 'zoomReset';
    case 'Escape':
      return 'exit';
    default:
      return null;
  }
}

/**
 * A horizontal swipe in paged mode. Swiping from left to right reveals what is on the left: the
 * next screen in Japanese direction, the previous one in Western direction.
 */
export function swipeAction(dx: number, dy: number, mode: ReaderDisplayMode, direction: ReaderDirection): ReaderAction | null {
  if (mode === 'vertical' || Math.abs(dx) < SWIPE_MIN_PX || Math.abs(dx) < Math.abs(dy) * 1.5) {
    return null;
  }

  return zoneAction(dx > 0 ? 'left' : 'right', mode, direction);
}
