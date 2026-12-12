export interface ImageResponse {
  body: ReadableStream<Uint8Array>;
  contentType: string;
  contentLength?: number;
  url: string;
  cancel(reason?: unknown): Promise<void>;
}
