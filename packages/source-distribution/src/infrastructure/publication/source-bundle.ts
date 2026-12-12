import type { BundledDependency } from '../../domain/models/publication/bundled-dependency.js';

/** Result of bundling a source for publication: package files plus the dependencies they embed. */
export interface SourceBundle {
  /** Package files to add to the archive: the ESM bundle and, with dependencies, their notices. */
  files: Map<string, Uint8Array>;
  dependencies: BundledDependency[];
}
