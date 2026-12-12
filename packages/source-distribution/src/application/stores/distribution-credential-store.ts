import type { DistributionHeader } from '../../domain/models/distribution/distribution-header.js';

export interface DistributionCredentialStore {
  get(indexUrl: string): DistributionHeader[] | undefined;
  set(indexUrl: string, headers: readonly DistributionHeader[] | null): Promise<void>;
}
