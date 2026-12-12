/** Disk space taken by stored library covers and downloaded chapters, in bytes. */
export interface StorageUsage {
  coversBytes: number;
  chaptersBytes: number;
  totalBytes: number;
}

/** Result of a bulk deletion; chapter deletions also report removed and kept downloads. */
export interface StorageCleanup {
  freedBytes: number;
  removed?: number | null;
  failed?: number | null;
}
