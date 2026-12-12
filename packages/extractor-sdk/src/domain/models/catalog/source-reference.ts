import type { SourceId } from '../source/source-id.js';
import type { JsonObject } from '../json/json-object.js';

/** Consumers persist and return metadata unchanged; only its source interprets it. */
export interface SourceReference {
  sourceId: SourceId;
  id: string;
  url: string;
  metadata: JsonObject;
}
