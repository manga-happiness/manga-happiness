import type { SourceId } from './source-id.js';
import type { SourceCapabilities } from './source-capabilities.js';

export interface SourceManifest {
  nsfw?: boolean;
  manifestVersion: number;
  /** Earliest host SDK version the source supports, without a pre-release suffix. */
  minimumSdk?: string;
  entrypoint: string;
  id: SourceId;
  name: string;
  language: string;
  version: string;
  capabilities: SourceCapabilities;
  upstream?: {
    repository: string;
    revision: string;
    path: string;
    sourceId?: string;
    license: string;
  };
  /**
   * Tachiyomi/Mihon source IDs this source accepts besides `upstream.sourceId`: earlier versions, former names
   * or, for an original source without `upstream`, the equivalent extension. Declaring them never makes an
   * original source an adaptation. The primary ID is `upstream.sourceId`, or the first accepted ID without it.
   */
  acceptedUpstreamSourceIds?: string[];
}
