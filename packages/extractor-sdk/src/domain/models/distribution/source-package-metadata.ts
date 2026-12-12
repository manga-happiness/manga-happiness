import type { SourcePackage } from './source-package.js';

export type SourcePackageMetadata = Omit<SourcePackage, 'url'>;
