import { chromeUserAgent } from '../../domain/services/user-agents.js';

/**
 * The User-Agent of the Chromium that solves challenges, as a headed Chrome reports it (a headless launch would
 * say `HeadlessChrome`). It launches the browser once, reads its version and closes it.
 */
export async function chromiumUserAgent(options: { executablePath?: string; launchTimeoutMs?: number } = {}): Promise<string> {
  const executablePath = options.executablePath ?? process.env.MANGA_BROWSER_EXECUTABLE;
  const browser = await (
    await import('playwright')
  ).chromium.launch({
    headless: true,
    timeout: options.launchTimeoutMs ?? 30000,
    ...(executablePath ? { executablePath } : {}),
  });

  try {
    return chromeUserAgent(browser.version());
  } finally {
    await browser.close().catch(() => {});
  }
}
