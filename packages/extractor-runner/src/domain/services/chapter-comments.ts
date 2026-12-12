/** Longest text the private runner contract accepts for a URL. */
const MAX_URL_LENGTH = 8192;

/**
 * Whether a source-supplied comments address may cross the runner boundary: an absolute HTTP(S)
 * URL with a host, without embedded credentials, whitespace or control characters.
 */
export function isPublicCommentsUrl(value: unknown): value is string {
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
 * Copy of a manga update whose chapters keep `commentsUrl` only when it is a public HTTP(S) URL.
 * Only the invalid field is dropped; every chapter and every other value is kept as returned.
 */
export function withPublicCommentsUrls(result: unknown): unknown {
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
      if (typeof chapter !== 'object' || chapter === null || Array.isArray(chapter) || !('commentsUrl' in chapter)) {
        return chapter;
      }

      if (isPublicCommentsUrl(chapter.commentsUrl)) {
        return chapter;
      }

      const rest: Record<string, unknown> = { ...chapter };

      delete rest.commentsUrl;

      return rest;
    }),
  };
}
