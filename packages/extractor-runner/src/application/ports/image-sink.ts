import type { ImageChunkSource } from '../models/image-chunk-source.js';

/** Writes an image to the backend as bounded chunks, honoring pause/resume and output priority. */
export interface ImageSink {
  /** Resolves with the number of bytes written once `stream-end` is out. */
  stream(operationId: string, interactive: boolean, next: ImageChunkSource, signal: AbortSignal): Promise<number>;
}
