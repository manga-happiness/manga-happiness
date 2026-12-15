// Pure layout of chapter images into screens. Behavior follows Komikku's pager (Apache-2.0,
// reference 290267dd4c99f5b46812240fb0e4bc6b3ee8c562); no code was copied.

import type { ReaderDirection, ReaderDisplayMode, ReaderImage, ReaderOptions } from '../../core/api/reader.models.js';

/** Size of an image when known; images of unknown size are laid out as portrait. */
export interface LayoutImage {
  width?: number | null;
  height?: number | null;
}

/** Image indexes of one screen in reading order (one image, two, or the whole strip in vertical mode). */
export type Screen = readonly number[];

export interface Layout {
  screens: Screen[];
  /** Screen that holds the anchor image. */
  anchor: number;
}

export function isWide(image: LayoutImage | undefined): boolean {
  return !!image?.width && !!image.height && image.width > image.height;
}

/** A page at least 2.5 times as tall as it is wide suggests a continuous strip. */
export function hasWebtoonPage(
  images: ReadonlyArray<Pick<ReaderImage, 'index' | 'sourcePage'>>,
  sizes: readonly (LayoutImage | null)[],
): boolean {
  let sourcePage: number | undefined;
  let ratio = 0;

  for (const image of images) {
    if (image.sourcePage !== sourcePage) {
      sourcePage = image.sourcePage;
      ratio = 0;
    }

    // Parts of one original page are displayed at the same width in the strip.
    const size = sizes[image.index];

    if (size?.width && size.height) {
      ratio += size.height / size.width;

      if (ratio >= 2.5) {
        return true;
      }
    }
  }

  return false;
}

/**
 * Screens for [images]. Vertical mode is one gapless strip. In paged mode with double page, images
 * before the start image are alone; from it, images are paired; a wide image is always alone and
 * pairing restarts after it; a last image without a pair is alone. Direction never changes pairing.
 */
export function layout(images: readonly LayoutImage[], options: ReaderOptions & { mode: ReaderDisplayMode }, anchorImage = 0): Layout {
  if (images.length === 0) {
    return { screens: [], anchor: 0 };
  }

  if (options.mode === 'vertical') {
    return { screens: [images.map((_, index) => index)], anchor: 0 };
  }

  const screens: number[][] = [];
  const start = Math.max(1, Math.floor(options.doublePageStart)) - 1;
  let index = 0;

  while (index < images.length) {
    const pairable =
      options.doublePage && index >= start && index + 1 < images.length && !isWide(images[index]) && !isWide(images[index + 1]);

    if (pairable) {
      screens.push([index, index + 1]);
      index += 2;
    } else {
      screens.push([index]);
      index += 1;
    }
  }

  return { screens, anchor: screenOf(screens, anchorImage) };
}

/** The screen holding [image], clamped to the available screens. */
export function screenOf(screens: readonly Screen[], image: number): number {
  const found = screens.findIndex((screen) => screen.includes(image));

  if (found >= 0) {
    return found;
  }

  return image <= 0 || screens.length === 0 ? 0 : screens.length - 1;
}

/** Left-to-right display order of a screen: the earlier image is on the right in Japanese direction. */
export function displayOrder(screen: Screen, direction: ReaderDirection): number[] {
  return direction === 'rtl' ? [...screen].reverse() : [...screen];
}

/** Whether a side of the screen (or arrow key) moves forward: mirrored in Japanese direction. */
export function sideMovesForward(side: 'left' | 'right', direction: ReaderDirection): boolean {
  return direction === 'rtl' ? side === 'left' : side === 'right';
}
