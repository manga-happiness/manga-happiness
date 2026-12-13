/** Which import a session is: into the caller's own collection or into the shared server catalog. */
export type MihonKind = 'personal' | 'server';

export type MihonSessionState = 'CONVERTING' | 'REVIEW' | 'APPLYING' | 'REPORTED';

export type MihonWorkState = 'PENDING' | 'MATCHED' | 'SKIPPED' | 'APPLIED' | 'FAILED';

export type MihonLinkState = 'PENDING' | 'CREATED' | 'KEPT_EXISTING' | 'SKIPPED';

export type MihonCredentialState = 'FOUND' | 'VALID' | 'REJECTED' | 'DIVERGENT' | 'ACCEPTED';

export interface MihonOffer {
  offerId: string;
  repositoryId: string;
  sourceId: string;
  name: string;
  version: string;
}

export interface MihonSource {
  upstreamId: string;
  name: string;
  state: 'MATCHED' | 'AMBIGUOUS' | 'MISSING';
  sourceId: string | null;
  candidates: string[];
  offers: MihonOffer[];
}

export interface MihonTarget {
  sourceId: string;
  mangaId: string;
  libraryId: string | null;
  title: string | null;
}

export interface MihonLink {
  provider: string;
  remoteId: string;
  remoteUrl: string | null;
  remoteTitle: string;
  state: MihonLinkState;
}

export interface MihonWorkResult {
  chaptersApplied: number;
  chaptersUnmatched: number;
  categoriesAdded: number;
  admitted: boolean;
  error: string | null;
}

export interface MihonWork {
  key: number;
  upstreamSource: string;
  title: string;
  state: MihonWorkState;
  reason: string | null;
  target: MihonTarget | null;
  manual: boolean;
  categories: string[];
  chapters: number;
  chaptersRead: number;
  links: MihonLink[];
  result: MihonWorkResult | null;
}

export interface MihonCredential {
  provider: string;
  state: MihonCredentialState;
  accountName: string | null;
}

export interface MihonSession {
  id: string;
  kind: MihonKind;
  state: MihonSessionState;
  createdAt: number;
  updatedAt: number;
  expiresAt: number;
  ignored: Record<string, number>;
  sources: MihonSource[];
  works: MihonWork[];
  credentials: MihonCredential[];
}

/** A server catalog work offered as a destination of the personal review. */
export interface MihonCatalogWork {
  libraryId: string;
  sourceId: string;
  mangaId: string;
  title: string;
  nsfw?: boolean;
  coverUrl: string | null;
  url: string | null;
}

/** A work of the caller's collection in the export review, with the reason it is left out. */
export interface MihonExportItem {
  libraryId: string;
  title: string;
  sourceId: string | null;
  exportable: boolean;
  reason: string | null;
  chaptersOmitted: number;
}

/** A destination chosen in the review: a catalog work, or (server import) a work found in an installed source. */
export type MihonTargetChoice = { libraryId: string } | { sourceId: string; mangaId: string };
