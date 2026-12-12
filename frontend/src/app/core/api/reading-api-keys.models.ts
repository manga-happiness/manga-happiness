/** A personal key of the reading API, as listed: its secret is never part of it. Revoked keys are deleted. */
export interface ReadingApiKey {
  id: string;
  name: string;
  createdAt: number;
  scopes: ReadingApiKeyScope[];
  /** How the key behaves in the OPDS catalog; it applies only with the `opds` scope. */
  opds: OpdsKeyOptions;
}

export type ReadingApiKeyScope = 'reading' | 'opds';

/** The media type a key announces for whole CBZ chapters. */
export type CbzMediaType = 'modern' | 'legacy' | 'compatible';

export const CBZ_MEDIA_TYPES: readonly CbzMediaType[] = ['modern', 'legacy', 'compatible'];

/** The OPDS options of a key. Automations are `readahead`, `removal` and `tracker:<connection id>`. */
export interface OpdsKeyOptions {
  recordProgress: boolean;
  markReadOnDownload: boolean;
  titleState: boolean;
  cbzMediaType: CbzMediaType;
  automations: string[];
}

/** The options a key gets when it gains OPDS. */
export const DEFAULT_OPDS_OPTIONS: OpdsKeyOptions = {
  recordProgress: true,
  markReadOnDownload: false,
  titleState: true,
  cbzMediaType: 'modern',
  automations: [],
};

/** One automation the signed-in user's role and tracker connections let OPDS reading trigger. */
export interface OpdsAutomationChoice {
  id: string;
  kind: 'readahead' | 'removal' | 'tracker';
  /** The display name of a tracker item's service. */
  provider?: string | null;
  accountName?: string | null;
}

/** A key just created and its secret, which only this response ever carries. */
export interface CreatedReadingApiKey {
  key: ReadingApiKey;
  secret: string;
}
