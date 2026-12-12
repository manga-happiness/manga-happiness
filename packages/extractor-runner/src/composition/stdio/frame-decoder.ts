import { FRAME_MAX_BYTES } from '@manga-happiness/runtime-protocol';

/**
 * Incremental decoder of backend frames. Anything outside the format throws, and the host ends
 * the generation: the backend never writes partial or loose text.
 */
export class FrameDecoder {
  private buffered: Buffer[] = [];
  private size = 0;

  push(data: Buffer): unknown[] {
    this.buffered.push(data);
    this.size += data.byteLength;
    const frames: unknown[] = [];

    for (;;) {
      if (this.size < 4) {
        return frames;
      }

      const all = this.buffered.length === 1 ? this.buffered[0]! : Buffer.concat(this.buffered);

      this.buffered = [all];
      const length = all.readUInt32BE(0);

      if (length < 2 || length > FRAME_MAX_BYTES) {
        throw new Error('Invalid frame length');
      }

      if (this.size < 4 + length) {
        return frames;
      }

      const frame = all.subarray(4, 4 + length);
      const rest = all.subarray(4 + length);

      this.buffered = rest.byteLength ? [rest] : [];
      this.size = rest.byteLength;

      if (frame[frame.byteLength - 1] !== 0x0a || frame.indexOf(0x0a) !== frame.byteLength - 1) {
        throw new Error('Backend frames carry exactly one JSON header line');
      }

      const header: unknown = JSON.parse(frame.subarray(0, frame.byteLength - 1).toString('utf8'));

      if (!header || typeof header !== 'object' || Array.isArray(header)) {
        throw new Error('Frame header is not a JSON object');
      }

      frames.push(header);
    }
  }
}
