/** FIFO admission shared by runtime contexts that use one human display. */
export class BrowserAdmission {
  private active = 0;
  private queue: { grant(): void; abort(): void }[] = [];

  constructor(private readonly capacity = 1) {
    if (!Number.isSafeInteger(capacity) || capacity < 1) {
      throw new RangeError('Invalid browser capacity');
    }
  }

  acquire(signal: AbortSignal): Promise<() => void> {
    signal.throwIfAborted();

    return new Promise((resolve, reject) => {
      let released = false;
      const release = () => {
        if (released) {
          return;
        }

        released = true;
        this.active--;
        this.queue.shift()?.grant();
      };
      const waiter = {
        grant: () => {
          signal.removeEventListener('abort', waiter.abort);
          this.active++;
          resolve(release);
        },
        abort: () => {
          this.queue = this.queue.filter((entry) => entry !== waiter);
          reject(signal.reason);
        },
      };

      if (this.active < this.capacity) {
        waiter.grant();
      } else {
        this.queue.push(waiter);
        signal.addEventListener('abort', waiter.abort, { once: true });
      }
    });
  }
}
