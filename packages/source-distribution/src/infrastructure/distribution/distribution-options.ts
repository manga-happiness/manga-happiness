import type { DistributionCredentialStore } from '../../application/stores/distribution-credential-store.js';

export interface DistributionOptions {
  allowLocalHttp?: boolean;
  /** Explicit development-only directory containing readable local index files. */
  localIndexRoot?: string;
  credentialStore?: DistributionCredentialStore;
  timeoutMs?: number;
  maxIndexBytes?: number;
  maxPackageBytes?: number;
  maxRedirects?: number;
  transport?: typeof fetch;
}
