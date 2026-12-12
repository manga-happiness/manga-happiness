import type { Writable } from 'node:stream';
import { encodeFrame } from './frames.js';

type Lane = 'control' | 'interactive' | 'background';

/**
 * The only writer of the protocol descriptor. Control messages go first, then interactive image
 * chunks, then background ones; producers of chunks wait until their frame is handed over, so a
 * slow pipe slows the source instead of growing memory.
 */
export class ProtocolOutput {
  private lanes: Record<Lane, { frame: Buffer; written: () => void }[]> = { control: [], interactive: [], background: [] };
  private writing = false;
  private failed?: Error;

  constructor(private readonly out: Writable) {
    out.on('error', (error) => {
      this.failed = error;
    });
  }

  /** Queues a JSON message ahead of every image chunk. */
  send(header: object): void {
    void this.enqueue('control', encodeFrame(header));
  }

  /** Resolves once the frame was handed to the descriptor. */
  write(lane: Lane, header: object, payload?: Uint8Array): Promise<void> {
    return this.enqueue(lane, encodeFrame(header, payload));
  }

  private enqueue(lane: Lane, frame: Buffer): Promise<void> {
    if (this.failed) {
      return Promise.reject(this.failed);
    }

    return new Promise((resolve) => {
      this.lanes[lane].push({ frame, written: resolve });
      void this.drain();
    });
  }

  private next(): { frame: Buffer; written: () => void } | undefined {
    return this.lanes.control.shift() ?? this.lanes.interactive.shift() ?? this.lanes.background.shift();
  }

  private async drain(): Promise<void> {
    if (this.writing) {
      return;
    }

    this.writing = true;

    try {
      for (let entry = this.next(); entry; entry = this.next()) {
        const ready = this.out.write(entry.frame);

        entry.written();

        if (!ready) {
          await new Promise<void>((resolve) => this.out.once('drain', resolve));
        }
      }
    } finally {
      this.writing = false;
    }
  }
}
