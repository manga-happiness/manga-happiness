/** Reads the next image chunk, or undefined at the end. */
export type ImageChunkSource = () => Promise<Uint8Array | undefined>;
