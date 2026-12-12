import { parseSourcePackageDeclaration, SourceError } from '@manga-happiness/extractor-sdk';
import type { SourceManifest } from '@manga-happiness/extractor-sdk';
import { manifestIdentity } from './manifest-identity.js';

/** Declarative file of the package contract: the list of the package's sources. */
export function packageDeclarationPath(packageVersion: number): 'sources.json' {
  if (packageVersion === 1) {
    return 'sources.json';
  }

  throw new SourceError('INCOMPATIBLE_SOURCE_CONTRACT', 'Unsupported package contract', { contract: 'packageVersion' });
}

/** Every source a package declares, read without running its code. */
export function declaredManifests(packageVersion: number, document: unknown): SourceManifest[] {
  packageDeclarationPath(packageVersion);

  return parseSourcePackageDeclaration(document).sources;
}

/** Whether the package declares exactly this manifest among its sources. */
export function declaresManifest(packageVersion: number, document: unknown, manifest: SourceManifest): boolean {
  const expected = manifestIdentity(manifest);

  return declaredManifests(packageVersion, document).some((declared) => manifestIdentity(declared) === expected);
}
