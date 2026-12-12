import { createDefaultContext, UnsupportedCapabilityError } from '@manga-happiness/extractor-sdk';
import type { BrowserCapability, HttpTransport, JsonValue, SourceContext, SourceLogger } from '@manga-happiness/extractor-sdk';

const offlineTransport: HttpTransport = {
  request: async () => {
    throw new UnsupportedCapabilityError('network');
  },
};
const offlineBrowser: BrowserCapability = {
  resolve: async () => {
    throw new UnsupportedCapabilityError('browser');
  },
};

/**
 * Context of an `offline` upstream identity call: no HTTP transport, browser, recovery or session,
 * so any access fails with `UNSUPPORTED_CAPABILITY` without consuming the source limits. Logging
 * is not network access, so the worker's [log] stays available.
 */
export function createOfflineContext(
  sourceId: string,
  preferences: Readonly<Record<string, JsonValue>>,
  log?: SourceLogger,
): SourceContext {
  return createDefaultContext({
    ...(log ? { log } : {}),
    sourceId,
    http: offlineTransport,
    browser: offlineBrowser,
    preferences: structuredClone(preferences) as Record<string, JsonValue>,
    sessionScope: { id: 'offline', generation: 1 },
  });
}
