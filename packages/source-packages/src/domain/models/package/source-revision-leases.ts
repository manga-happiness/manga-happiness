import { SourceError } from '@manga-happiness/extractor-sdk';
import type { ImageResponse, Source } from '@manga-happiness/extractor-sdk';

/** A lease outlives cancellation until the operation or binary stream actually settles. */
export class SourceRevisionLeases {
  private count = 0;
  private accepting = true;
  private revoked = false;
  private waiters = new Set<() => void>();

  get active(): number {
    return this.count;
  }

  stopAdmissions(): void {
    this.accepting = false;
  }

  resumeAdmissions(): void {
    if (!this.revoked) {
      this.accepting = true;
    }
  }

  revoke(): void {
    this.revoked = true;
    this.accepting = false;
  }

  acquire(): () => void {
    if (!this.accepting || this.revoked) {
      throw new SourceError('STALE_SOURCE_REVISION', 'Source revision is draining or retired');
    }

    this.count++;
    let released = false;

    return () => {
      if (released) {
        return;
      }

      released = true;
      this.count--;

      if (this.count === 0) {
        for (const done of [...this.waiters]) {
          done();
        }
      }
    };
  }

  async drain(signal?: AbortSignal): Promise<void> {
    signal?.throwIfAborted();

    if (this.count === 0) {
      return;
    }

    await new Promise<void>((resolve, reject) => {
      const cleanup = () => {
        this.waiters.delete(done);
        signal?.removeEventListener('abort', cancel);
      };
      const done = () => {
        cleanup();
        resolve();
      };
      const cancel = () => {
        cleanup();
        reject(signal?.reason);
      };

      this.waiters.add(done);
      signal?.addEventListener('abort', cancel, { once: true });
    });
  }

  wrap(source: Source): Source {
    return new Proxy(source, {
      get: (target, property, receiver) => {
        const method: unknown = Reflect.get(target, property, receiver);

        if (typeof method !== 'function') {
          return method;
        }

        return async (...args: unknown[]) => {
          const release = this.acquire();

          try {
            const result: unknown = await Reflect.apply(method, target, args);

            if (property === 'getImage' || property === 'getCover') {
              return this.image(result as ImageResponse, release);
            }

            release();

            return result;
          } catch (error) {
            release();

            throw error;
          }
        };
      },
    });
  }

  private image(image: ImageResponse, release: () => void): ImageResponse {
    const reader = image.body.getReader();
    let ended = false;
    const finish = () => {
      if (!ended) {
        ended = true;
        reader.releaseLock();
        release();
      }
    };
    const cancel = async (reason?: unknown) => {
      try {
        await reader.cancel(reason);
        await image.cancel(reason);
      } finally {
        finish();
      }
    };
    const body = new ReadableStream<Uint8Array>(
      {
        async pull(controller) {
          try {
            const next = await reader.read();

            if (next.done) {
              controller.close();
              finish();
            } else {
              controller.enqueue(next.value);
            }
          } catch (error) {
            controller.error(error);
            finish();
          }
        },
        cancel,
      },
      { highWaterMark: 0 },
    );

    return { ...image, body, cancel };
  }
}
