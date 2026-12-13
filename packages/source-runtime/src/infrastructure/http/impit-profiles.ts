import type { Browser } from 'impit';
import { userAgentBrowser } from '../../domain/services/user-agents.js';

/** The impit release whose browser profiles this table lists; the image and runner releases pin it. */
export const IMPIT_VERSION = '0.14.10';

/**
 * Every header an impit profile adds by itself. The wire sends each one the request lacks with an empty value,
 * which impit drops, so the site receives only what the source and the runtime set.
 */
export const IMPIT_PROFILE_HEADERS = [
  'accept',
  'accept-encoding',
  'accept-language',
  'priority',
  'sec-ch-ua',
  'sec-ch-ua-mobile',
  'sec-ch-ua-platform',
  'sec-fetch-dest',
  'sec-fetch-mode',
  'sec-fetch-site',
  'sec-fetch-user',
  'te',
  'upgrade-insecure-requests',
  'user-agent',
];

const CHROME = [100, 101, 104, 107, 110, 116, 124, 125, 131, 136, 142, 151, 155, 156, 157];
const FIREFOX = [128, 133, 135, 144, 158];

/**
 * The impit profile that matches a User-Agent: the newest profile of its browser family at or below its major
 * version (the oldest when it predates them all), or none for a User-Agent that claims no known browser.
 */
export function impitProfile(userAgent: string): Browser | undefined {
  const browser = userAgentBrowser(userAgent);

  if (!browser) {
    return undefined;
  }

  const versions = browser.family === 'chrome' ? CHROME : FIREFOX;
  const version = versions.filter((candidate) => candidate <= browser.major).at(-1) ?? versions[0]!;

  return `${browser.family}${version}` as Browser;
}
