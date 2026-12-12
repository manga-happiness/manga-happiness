/**
 * The User-Agent a desktop Chrome on Linux sends for a Chromium [version] such as `159.0.8154.6`: Chrome reports
 * only the major version and a frozen platform, so every build of that major sends the same string.
 */
export function chromeUserAgent(version: string): string {
  const major = /^(\d{2,4})(?:\.\d+){0,3}$/.exec(version.trim())?.[1];

  if (!major) {
    throw new RangeError('Chromium version must start with its major number');
  }

  return `Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${major}.0.0.0 Safari/537.36`;
}
