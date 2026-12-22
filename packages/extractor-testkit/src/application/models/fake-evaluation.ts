import type { JsonValue } from '@manga-happiness/extractor-sdk';

/** What a programmable `evaluate` of a fake page answers for one script and argument. */
export type FakeEvaluation = (script: string, argument: JsonValue | undefined) => JsonValue | Promise<JsonValue>;
