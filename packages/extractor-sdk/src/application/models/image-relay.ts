/** How a validated image continues: the bytes already read and the response they came from. */
export interface ImageRelay {
  response: Response;
  /** Chunks read while validating, in order; the response body continues after them. */
  prefix: Uint8Array[];
  ended: boolean;
}
