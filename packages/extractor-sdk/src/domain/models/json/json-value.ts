import type { JsonObject } from './json-object.js';

export type JsonValue = null | boolean | number | string | JsonValue[] | JsonObject;
