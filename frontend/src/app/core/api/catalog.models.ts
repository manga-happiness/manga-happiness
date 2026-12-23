// Public catalog contracts of the Kotlin application API. Identifiers are textual.
export interface Source {
  sourceRevision?: string;
  id: string;
  name: string;
  language: string;
  version: string;
  capabilities: Record<string, boolean>;
}

export interface Choice {
  value: string;
  label: string;
}

export interface Definition {
  id: string;
  label: string;
  type: string;
  defaultValue: unknown;
  description?: string | null;
  choices: Choice[];
  dynamic?: boolean;
}

export interface Preferences {
  definitions: Definition[];
  values: Record<string, unknown>;
}

export interface Manga {
  libraryId?: string | null;
  librarySourceId?: string | null;
  bindingRevision?: number | null;
  inLibrary?: boolean;
  sourceId: string;
  id: string;
  title: string;
  description: string | null;
  genres: string[];
  coverUrl: string | null;
  url: string | null;
  /** The category IDs of a library work. */
  categories?: string[];
  /** Whether the work is NSFW: a library work's effective classification, otherwise its installed source's. */
  nsfw?: boolean;
  /** A library work's own classification; absent outside the library. */
  nsfwClassification?: WorkNsfw | null;
}

/** A library work's own NSFW classification: Yes, No or inherited from its installed source. */
export type WorkNsfw = 'YES' | 'NO' | 'INHERIT';

export interface Chapter {
  id: string;
  /** The chapter's own identity, also for works detached from their source. */
  sourceId?: string;
  mangaId?: string;
  /** A completed download with files exists, so every role can read it. */
  downloaded?: boolean;
  name: string;
  number: string | null;
  /** The reader's zero-based order, computed by the server from canonical chapter numbers. */
  readingOrder: number;
  uploadedAt: string | null;
  url: string | null;
  /** In a library work, false once the source no longer lists the chapter. */
  availableAtSource?: boolean;
  /** Chapters of a library work that this one replaced as a repost. */
  replaced?: ReplacedChapter[];
  /**
   * In a library work, the download the reader opens is of a previous version of the chapter (the
   * source changed its ID); a curator can still download this version.
   */
  downloadedPreviousVersion?: boolean;
  /** In a library work, the latest variant of this chapter number, which "Baixar versão mais atual" downloads. */
  latestVersionId?: string | null;
  /** The other current chapters with this chapter number, shown as one chapter with this one. */
  variants?: ReplacedChapter[];
  /** The downloaded chapter the reader opens for this chapter, which deleting its files names. */
  downloadId?: string | null;
  /**
   * In a library work, a chapter a chapter import created because the source does not list it: it is
   * read only from its download and leaves the work when that download is deleted.
   */
  local?: boolean;
  /**
   * Link of the chapter's thumbnail, relative to the application base: versioned by content once the
   * server stores a copy, absent when there is none.
   */
  thumbnailUrl?: string | null;
}

/** A library chapter the source replaced by a repost, shown with its replacement. */
export interface ReplacedChapter {
  id: string;
  name: string;
  number: string | null;
  sourceId: string;
  mangaId: string;
  downloaded: boolean;
  /** Whether the source still lists it, so it can be downloaded; a version a repost replaced never is. */
  availableAtSource?: boolean;
}

/** What curators receive of a library work besides what it shows; readers never do. */
export interface WorkMetadata {
  /** Advances with every edit, migration and change of the alternative names; an edit sends it back. */
  revision: number;
  sourceTitle: string;
  sourceDescription: string | null;
  /** A person chose the name, by editing it or keeping it in a migration. */
  titleChosen: boolean;
  descriptionChosen: boolean;
  coverStored: boolean;
  /** A person uploaded the cover or kept it in a migration. */
  coverChosen: boolean;
}

/** A null name or description follows the source; the alternative names are the whole list the person left. */
export interface WorkMetadataEdit {
  revision: number;
  title: string | null;
  description: string | null;
  alternativeTitles: string[];
}

export interface Details {
  /** The other names of the work, in the order the server shows them. */
  alternativeTitles?: string[];
  metadata?: WorkMetadata | null;
  obtainedAt?: number;
  addedAt?: number;
  chaptersObtainedAt?: number | null;
  chaptersNeedRefresh?: boolean;
  manga: Manga;
  chapters: Chapter[];
}

export type RefreshPart = 'ALL' | 'DETAILS' | 'CHAPTERS';

export interface SearchResult {
  items: Manga[];
  page: number;
  hasNextPage: boolean;
}

export interface CatalogCacheSettings {
  searchTtlMinutes: number;
  detailsTtlMinutes: number;
}
