import type { JsonObject, JsonValue } from '@manga-happiness/extractor-sdk';

export interface RetainedOperationResult {
  operationId: string;
  sessionId: string;
  generation: number;
  interventionId: string;
  reference: JsonObject;
  result: JsonValue;
  expiresAt: number;
}
