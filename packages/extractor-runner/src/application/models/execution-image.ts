/**
 * An image returned by source code. `relay` names a main-thread response body the image still
 * mirrors after `prefix`; `stream` names a body owned by the worker.
 */
export interface ExecutionImage {
  contentType: string;
  contentLength?: number;
  url: string;
  body: { relay: number; prefix: ArrayBuffer[]; ended: boolean } | { stream: number; owner?: number };
}
