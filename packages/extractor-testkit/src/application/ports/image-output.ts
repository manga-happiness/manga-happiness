import type { ImageResponse } from '@manga-happiness/extractor-sdk';

/** Receives an image stream returned by a source method and reports where it went. */
export type ImageOutput = (image: ImageResponse) => Promise<unknown>;
