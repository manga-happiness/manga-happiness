/** The `Accept-Language` the runtime sends for a source. */
export interface RequestLanguage {
  header: string;
  /** Whether it replaces the one a source sets, instead of only filling its absence. */
  replaces: boolean;
}
