import type { SourceManifest } from '@manga-happiness/extractor-sdk';
import { canonicalJson } from './canonical-json.js';

export function manifestIdentity(manifest: SourceManifest): string {
  return canonicalJson(manifest);
}
