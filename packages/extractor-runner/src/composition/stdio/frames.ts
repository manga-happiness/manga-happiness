import { FRAME_MAX_BYTES } from '@manga-happiness/runtime-protocol';

/** One length-prefixed frame: a JSON header line, then raw bytes for `chunk` frames only. */
export function encodeFrame(header: object, payload?: Uint8Array): Buffer {
  const json = Buffer.from(JSON.stringify(header) + '\n', 'utf8');
  const length = json.byteLength + (payload?.byteLength ?? 0);

  if (length > FRAME_MAX_BYTES) {
    throw new Error('Frame exceeds the protocol limit');
  }

  const prefix = Buffer.alloc(4);

  prefix.writeUInt32BE(length);

  return payload ? Buffer.concat([prefix, json, payload]) : Buffer.concat([prefix, json]);
}
