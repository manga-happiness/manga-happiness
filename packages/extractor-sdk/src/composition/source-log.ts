import type { SourceContext } from '../application/ports/source-context.js';
import type { SourceLogger } from '../application/ports/source-logger.js';
import { ConsoleSourceLogger } from '../infrastructure/logging/console-source-logger.js';

const fallback = new ConsoleSourceLogger();

/**
 * The logger of [context]: the host's capability when it offers one, otherwise a console logger
 * with the same severities and the tags in the text. Sources log through this helper so they
 * work with every host, including standalone tools and hosts older than the capability.
 */
export function sourceLog(context: Pick<SourceContext, 'log'>): SourceLogger {
  return context.log ?? fallback;
}
