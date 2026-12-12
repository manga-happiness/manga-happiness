import { parseSourcePackage } from '@manga-happiness/extractor-sdk';
import type { SourceOffer } from '@manga-happiness/extractor-sdk';
import { DistributionClient } from '../distribution/distribution-client.js';
import { LocalSourcePackageStore } from './local-source-package-store.js';
import type { PackageLimits, PreparedSourcePackage } from '@manga-happiness/source-packages';

/** Standalone package tooling only. The runner receives confirmed files over the private protocol. */
export class SourcePackageStore extends LocalSourcePackageStore {
  constructor(
    root: string,
    private readonly distribution = new DistributionClient(),
    limits: PackageLimits = {},
  ) {
    super(root, limits);
  }

  async prepare(offer: SourceOffer, signal?: AbortSignal, repositoryUrl?: string): Promise<PreparedSourcePackage> {
    const { url, bytes } = parseSourcePackage(offer.package);
    const archive = await this.distribution.package(url, bytes, signal, repositoryUrl);

    return this.prepareBytes(offer, archive, signal);
  }
}
