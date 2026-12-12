import { describe, expect, it } from 'vitest';
import type { Chapter } from '../../../core/api/catalog.models.js';
import { chaptersInReadingOrder } from './chapter-order.js';

function chapter(id: string, number: string | null, readingOrder: number): Chapter {
  return { id, name: `Capítulo ${number ?? id}`, number, readingOrder, uploadedAt: null, url: null };
}

describe('chaptersInReadingOrder', () => {
  it('follows the order computed by the server, decimals and unnumbered chapters included', () => {
    // Newest first, as sources list them; the server placed 10,5 between 10 and 11 and kept Extra in its slot.
    const listed = [chapter('c11', '11', 3), chapter('extra', null, 2), chapter('c10.5', '10,5', 1), chapter('c10', '010', 0)];

    expect(chaptersInReadingOrder(listed).map((item) => item.id)).toEqual(['c10', 'c10.5', 'extra', 'c11']);
  });

  it('does not reorder by the displayed numbers', () => {
    const listed = [chapter('a', '2', 0), chapter('b', '1', 1)];

    expect(chaptersInReadingOrder(listed).map((item) => item.id)).toEqual(['a', 'b']);
  });
});
