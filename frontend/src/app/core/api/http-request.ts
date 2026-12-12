import type { Observable } from 'rxjs';

/**
 * Converts a single-response HttpClient observable into a Promise. When a signal is provided, the
 * request is unsubscribed (and aborted by HttpClient) as soon as the signal aborts; the Promise
 * then rejects with the signal reason. Callers still guard published results with their own
 * operation tokens because not every flow can be cancelled.
 */
export function request<T>(source: Observable<T>, signal?: AbortSignal): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    if (signal?.aborted) {
      reject(signal.reason);

      return;
    }

    let settled = false;
    let value: T | undefined;
    const abort = () => {
      subscription.unsubscribe();
      reject(signal?.reason);
    };
    const subscription = source.subscribe({
      next: (next) => {
        settled = true;
        value = next;
      },
      error: (error: unknown) => {
        signal?.removeEventListener('abort', abort);
        reject(error);
      },
      complete: () => {
        signal?.removeEventListener('abort', abort);

        if (settled) {
          resolve(value as T);
        } else {
          reject(new Error('Empty response'));
        }
      },
    });

    if (!subscription.closed) {
      signal?.addEventListener('abort', abort, { once: true });
    }
  });
}

export const segment = encodeURIComponent;
