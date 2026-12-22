/** Longest text the private runner contract accepts for a URL. */
const MAX_URL_LENGTH = 8192;

/** Chapter fields that carry a public address of the source site. */
const CHAPTER_URL_FIELDS = ['commentsUrl', 'thumbnailUrl'] as const;

/**
 * Whether a source-supplied chapter address (comments, thumbnail) may cross the runner boundary: an
 * absolute HTTP(S) URL with a host, without embedded credentials, whitespace or control characters.
 */
export function isPublicChapterUrl(value: unknown): value is string {
  if (typeof value !== 'string' || value.length > MAX_URL_LENGTH || !/^https?:\/\//.test(value)) {
    return false;
  }

  // eslint-disable-next-line no-control-regex
  if (/[\s\u0000-\u001f\u007f]/.test(value)) {
    return false;
  }

  try {
    const parsed = new URL(value);

    return (
      (parsed.protocol === 'http:' || parsed.protocol === 'https:') &&
      parsed.hostname.length > 0 &&
      parsed.username === '' &&
      parsed.password === ''
    );
  } catch {
    return false;
  }
}

/**
 * Copy of a manga update whose chapters keep `commentsUrl` and `thumbnailUrl` only when they are public
 * HTTP(S) URLs, and `thumbnailUrl` only when the agreed contract level carries it ([thumbnails]). Only
 * those fields are dropped; every chapter and every other value is kept as returned.
 */
export function withPublicChapterUrls(result: unknown, thumbnails: boolean): unknown {
  if (typeof result !== 'object' || result === null || Array.isArray(result)) {
    return result;
  }

  const chapters = (result as { chapters?: unknown }).chapters;

  if (!Array.isArray(chapters)) {
    return result;
  }

  return {
    ...result,
    chapters: chapters.map((chapter: unknown) => {
      if (typeof chapter !== 'object' || chapter === null || Array.isArray(chapter)) {
        return chapter;
      }

      const fields = CHAPTER_URL_FIELDS.filter(
        (field) =>
          field in chapter &&
          (!isPublicChapterUrl((chapter as Record<string, unknown>)[field]) || (field === 'thumbnailUrl' && !thumbnails)),
      );

      if (!fields.length) {
        return chapter;
      }

      const rest: Record<string, unknown> = { ...chapter };

      for (const field of fields) {
        delete rest[field];
      }

      return rest;
    }),
  };
}
