/** Source functions the main thread may call back during one operation (retries, collectors). */
export class WorkerCallbacks {
  private next = 1;
  private callbacks = new Map<number, (args: unknown[], signal: AbortSignal) => unknown>();

  register(callback: (args: unknown[], signal: AbortSignal) => unknown): number {
    const id = this.next++;

    this.callbacks.set(id, callback);

    return id;
  }

  release(id: number): void {
    this.callbacks.delete(id);
  }

  async invoke(id: number, args: unknown[], signal: AbortSignal): Promise<unknown> {
    const callback = this.callbacks.get(id);

    if (!callback) {
      throw new Error('Callback is no longer available');
    }

    return callback(args, signal);
  }
}
