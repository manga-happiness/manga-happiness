import type { Source } from './source.js';
import type { SourceContext } from './source-context.js';

export type SourceFactory = (context?: SourceContext) => Source;
