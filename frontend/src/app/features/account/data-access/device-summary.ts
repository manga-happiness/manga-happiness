/** The browser and system a User-Agent names, when a simple match recognizes them. */
export interface DeviceSummary {
  browser: string | null;
  system: string | null;
}

// Order matters: browsers built on Chromium also name Chrome and Safari, and Chrome names Safari.
const browsers: readonly (readonly [RegExp, string])[] = [
  [/\bEdg(?:e|A|iOS)?\//, 'Edge'],
  [/\bOPR\/|\bOpera\b/, 'Opera'],
  [/\bSamsungBrowser\//, 'Samsung Internet'],
  [/\bVivaldi\//, 'Vivaldi'],
  [/\b(?:Firefox|FxiOS)\//, 'Firefox'],
  [/\b(?:Chrome|CriOS|Chromium)\//, 'Chrome'],
  [/\bVersion\/[\d.]+.*\bSafari\//, 'Safari'],
];

// iOS and Android also name the systems they derive from (Mac OS X, Linux).
const systems: readonly (readonly [RegExp, string])[] = [
  [/\bWindows\b/, 'Windows'],
  [/\b(?:iPhone|iPad|iPod)\b/, 'iOS'],
  [/\bAndroid\b/, 'Android'],
  [/\bCrOS\b/, 'ChromeOS'],
  [/\bMac OS X\b|\bMacintosh\b/, 'macOS'],
  [/\bLinux\b/, 'Linux'],
];

const match = (text: string, candidates: readonly (readonly [RegExp, string])[]) =>
  candidates.find(([pattern]) => pattern.test(text))?.[1] ?? null;

/**
 * A short summary of the device of a session from the User-Agent it reported, by a plain match of
 * well-known browsers and systems (no library). Anything else stays unrecognized.
 */
export function deviceSummary(userAgent: string | null | undefined): DeviceSummary {
  const text = userAgent ?? '';

  return { browser: match(text, browsers), system: match(text, systems) };
}
