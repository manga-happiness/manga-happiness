import type { RpcPort } from './rpc-port.js';

/** Main-thread services a worker's proxies call: HTTP, bodies, browser, recovery and pages. */
export interface WorkerHost {
  attach(worker: number, rpc: RpcPort): void;
  /** Releases what a worker held (open bodies, pages) when it ends. */
  detach(worker: number): void;
}
