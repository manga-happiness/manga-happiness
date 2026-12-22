/** Disk space taken by stored library covers, stored chapter thumbnails and downloaded chapters, in bytes. */
export interface StorageUsage {
  coversBytes: number;
  thumbnailsBytes: number;
  chaptersBytes: number;
  totalBytes: number;
}

/** Result of a bulk deletion; chapter deletions also report removed and kept downloads. */
export interface StorageCleanup {
  freedBytes: number;
  removed?: number | null;
  failed?: number | null;
}
