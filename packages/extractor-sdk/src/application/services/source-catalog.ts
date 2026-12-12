import type { Source } from '../ports/source.js';
import type { SourceFactory } from '../ports/source-factory.js';
import type { SourceContext } from '../ports/source-context.js';
import type { SourceManifest } from '../../domain/models/source/source-manifest.js';
import { SourceError } from '../../domain/models/source/source-error.js';

export class SourceCatalog {
  private factories = new Map<string, { manifest: SourceManifest; factory: SourceFactory }>();

  constructor(entries: Array<{ manifest: SourceManifest; factory: SourceFactory }>) {
    for (const entry of entries) {
      if (this.factories.has(entry.manifest.id)) {
        throw new SourceError('INVALID_ARGUMENT', 'Duplicate source identifier');
      }

      this.factories.set(entry.manifest.id, entry);
    }
  }

  list(): SourceManifest[] {
    return [...this.factories.values()].map(({ manifest }) => structuredClone(manifest));
  }

  create(id: string, context?: SourceContext): Source {
    const entry = this.factories.get(id);

    if (!entry) {
      throw new SourceError('INVALID_ARGUMENT', 'Unknown source identifier');
    }

    const source = entry.factory(context);

    if (source.manifest.id !== id) {
      throw new SourceError('INVALID_RESPONSE', 'Factory returned a different source identity');
    }

    return source;
  }
}
