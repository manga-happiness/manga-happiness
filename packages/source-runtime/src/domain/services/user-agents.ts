import type { UserAgentBrowser } from '../models/identity/user-agent-browser.js';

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

/**
 * The engine a User-Agent claims: the Chrome family (Chrome, Chromium, Edge, Opera, headless Chrome) or
 * Firefox. Chrome and Firefox on iOS run WebKit and claim neither.
 */
export function userAgentBrowser(userAgent: string): UserAgentBrowser | undefined {
  if (/\b(?:CriOS|FxiOS|EdgiOS)\//.test(userAgent)) {
    return undefined;
  }

  const chromium = /\b(?:HeadlessChrome|Chrome|Chromium)\/(\d{2,4})\./.exec(userAgent);

  if (chromium) {
    return { family: 'chrome', major: Number(chromium[1]) };
  }

  const firefox = /\bFirefox\/(\d{2,4})\./.exec(userAgent);

  return firefox ? { family: 'firefox', major: Number(firefox[1]) } : undefined;
}

const GREASE_CHARACTERS = [' ', '(', ':', '-', '.', '/', ')', ';', '=', '?', '_'];
const GREASE_VERSIONS = ['8', '99', '24'];
const BRAND_ORDERS = [
  [0, 1, 2],
  [0, 2, 1],
  [1, 0, 2],
  [1, 2, 0],
  [2, 0, 1],
  [2, 1, 0],
];

/**
 * The low-entropy client hints a Chrome-family browser sends with every request, derived from its User-Agent
 * as Chromium builds them: the brand list shuffled and greased by the major version, the mobile flag and the
 * platform. Empty for a User-Agent outside the Chrome family, which sends none.
 */
export function chromeClientHints(userAgent: string): [string, string][] {
  const browser = userAgentBrowser(userAgent);

  if (browser?.family !== 'chrome') {
    return [];
  }

  const seed = browser.major;
  const edge = /\bEdg\/(\d+)/.exec(userAgent)?.[1];
  const opera = /\bOPR\/(\d+)/.exec(userAgent)?.[1];
  const brand: [string, string] = edge ? ['Microsoft Edge', edge] : opera ? ['Opera', opera] : ['Google Chrome', String(seed)];
  const order = BRAND_ORDERS[seed % BRAND_ORDERS.length]!;
  const brands: [string, string][] = [];

  brands[order[0]!] = [
    `Not${GREASE_CHARACTERS[seed % GREASE_CHARACTERS.length]}A${GREASE_CHARACTERS[(seed + 1) % GREASE_CHARACTERS.length]}Brand`,
    GREASE_VERSIONS[seed % GREASE_VERSIONS.length]!,
  ];
  brands[order[1]!] = ['Chromium', String(seed)];
  brands[order[2]!] = brand;

  return [
    ['sec-ch-ua', brands.map(([name, version]) => `"${name}";v="${version}"`).join(', ')],
    ['sec-ch-ua-mobile', /\bMobile\b/.test(userAgent) ? '?1' : '?0'],
    ['sec-ch-ua-platform', `"${userAgentPlatform(userAgent)}"`],
  ];
}

function userAgentPlatform(userAgent: string): string {
  if (/\bWindows\b/.test(userAgent)) {
    return 'Windows';
  }

  if (/\bAndroid\b/.test(userAgent)) {
    return 'Android';
  }

  if (/\bCrOS\b/.test(userAgent)) {
    return 'Chrome OS';
  }

  if (/\bMac OS X\b|\bMacintosh\b/.test(userAgent)) {
    return 'macOS';
  }

  return /\bLinux\b|\bX11\b/.test(userAgent) ? 'Linux' : 'Unknown';
}
