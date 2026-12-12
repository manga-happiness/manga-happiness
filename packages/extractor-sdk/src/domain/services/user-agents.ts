/**
 * User-Agent of a session nobody configured: a desktop Chrome on Linux, as the Chromium the tooling runs with
 * reports itself. A host that solves challenges replaces it with its solver's own, since a challenge cookie only
 * works with the User-Agent it was issued to.
 */
export const DEFAULT_USER_AGENT = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36';
