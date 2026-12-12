import type { ReaderImage } from '../../core/api/reader.models.js';
import type { ChapterProgress, ReadingPosition } from '../../core/api/reading-progress.models.js';

/**
 * 0-based image a chapter opens at: the explicit 1-based `?image=` first, else the saved partial
 * position, else the first image. A saved position is matched by source page and part, then by
 * source page alone (which carries it between online and downloaded readings), then by index.
 */
export function resumeIndex(
  images: readonly ReaderImage[],
  progress: ChapterProgress | null | undefined,
  requested: number | null,
): number {
  const total = images.length;

  if (total === 0) {
    return 0;
  }

  if (requested !== null) {
    return Math.min(Math.max(requested, 0), total - 1);
  }

  const saved = progress?.state === 'reading' ? progress.position : null;

  if (!saved) {
    return 0;
  }

  const exact = images.findIndex((image) => image.sourcePage === saved.sourcePage && image.part === saved.part);

  if (exact >= 0) {
    return exact;
  }

  const page = images.findIndex((image) => image.sourcePage === saved.sourcePage);

  if (page >= 0) {
    return page;
  }

  return saved.imageIndex < total ? saved.imageIndex : 0;
}

/** The position of the screen that starts at image [index]. */
export function positionOf(images: readonly ReaderImage[], index: number): ReadingPosition | null {
  const image = images[index];

  return image ? { sourcePage: image.sourcePage, part: image.part, imageIndex: index } : null;
}

export function samePosition(a: ReadingPosition | null | undefined, b: ReadingPosition | null | undefined): boolean {
  return !!a && !!b && a.sourcePage === b.sourcePage && a.part === b.part && a.imageIndex === b.imageIndex;
}
