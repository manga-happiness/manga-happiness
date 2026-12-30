#!/usr/bin/env node
import { readFile } from 'node:fs/promises';
import { parseArgs } from 'node:util';
import { createDefaultContext, DefaultHttpTransport, MemorySession, SourceError } from '@manga-happiness/extractor-sdk';
import type { JsonValue, SessionIdentity, SourceContext } from '@manga-happiness/extractor-sdk';
import { createStandaloneContextFromFile, loadChromeWire } from '@manga-happiness/source-runtime';
import { invokeSource } from './invoke-source.js';
import { loadSource } from '../infrastructure/modules/load-source.js';

try {
  const { values } = parseArgs({
    options: {
      factory: { type: 'string' },
      export: { type: 'string', default: 'createSource' },
      source: { type: 'string' },
      method: { type: 'string' },
      input: { type: 'string' },
      output: { type: 'string' },
      preferences: { type: 'string' },
      identity: { type: 'string' },
      'runtime-config': { type: 'string' },
      help: { type: 'boolean' },
    },
  });

  if (values.help) {
    console.log(
      'extractor --factory <module-or-file> [--source <id>] --method <public-method> [--input input.json] [--output image] [--preferences preferences.json] [--identity identity.json | --runtime-config runtime.json]',
    );
  } else {
    if (!values.factory || !values.method) {
      throw new Error('--factory and --method are required');
    }

    const json = async (path: string | undefined): Promise<unknown> => {
      if (!path) {
        return {};
      }

      try {
        return JSON.parse(await readFile(path, 'utf8'));
      } catch {
        throw new SourceError('INVALID_RESPONSE', 'CLI input could not be read as JSON');
      }
    };
    let context: SourceContext;
    let close: () => Promise<void>;
    const preferences = (await json(values.preferences)) as Record<string, JsonValue>;

    if (values['runtime-config']) {
      if (values.identity) {
        throw new Error('Use either --identity or --runtime-config');
      }

      const standalone = await createStandaloneContextFromFile(values['runtime-config'], preferences);

      context = standalone;
      close = () => standalone.close();
    } else {
      const identity = (await json(values.identity)) as {
        identity?: SessionIdentity;
        cookies?: Array<{ url: string; cookie: string }>;
      };
      const session = new MemorySession(identity.identity);

      for (const cookie of identity.cookies ?? []) {
        await session.mergeCookies(cookie.url, [cookie.cookie], session.generation);
      }

      const http = new DefaultHttpTransport({ session, wire: await loadChromeWire() });

      context = createDefaultContext({ http, preferences });
      close = () => http.close();
    }

    const controller = new AbortController();
    const cancel = () => controller.abort(new DOMException('Cancelled by user', 'AbortError'));

    process.once('SIGINT', cancel);

    try {
      const source = await loadSource(values.factory, context, values.export, values.source);
      const result = await invokeSource(source, values.method, await json(values.input), { signal: controller.signal }, values.output);

      console.log(JSON.stringify(result, null, 2));
    } finally {
      process.removeListener('SIGINT', cancel);
      await close();
    }
  }
} catch (error) {
  console.error(
    JSON.stringify({
      error: error instanceof SourceError ? error.code : 'CLI_ERROR',
      message: error instanceof Error ? error.message : String(error),
      // When the site accepts another attempt, for `SOURCE_LIMITED` and `SERVER_BLOCKED`.
      ...(error instanceof SourceError && typeof error.details.pausedUntil === 'number'
        ? { pausedUntil: new Date(error.details.pausedUntil).toISOString() }
        : {}),
    }),
  );
  process.exitCode = 1;
}
