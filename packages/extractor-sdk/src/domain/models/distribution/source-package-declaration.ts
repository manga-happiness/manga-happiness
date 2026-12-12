import type { SourceManifest } from '../source/source-manifest.js';

/** Declarative `sources.json` of a package: every source it contains, verifiable without running code. */
export interface SourcePackageDeclaration {
  sources: SourceManifest[];
}
