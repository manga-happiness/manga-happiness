/**
 * Resolves a path of the application, as the server returns it (`/api/...`, `/interventions/...`),
 * against the document base, so it keeps the deployment prefix of `<base href>`. Callers validate
 * the path first (a leading `/`, never `//`); any other value is returned unchanged.
 */
export function applicationUrl(path: string, base: string = document.baseURI): string {
  if (!path.startsWith('/') || path.startsWith('//')) {
    return path;
  }

  return new URL(path.slice(1), base).href;
}

/** The WebSocket address of an application path relative to the document base (`api/...`). */
export function applicationSocketUrl(path: string, base: string = document.baseURI): string {
  const url = new URL(path, base);

  url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:';

  return url.href;
}
