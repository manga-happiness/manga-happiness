import assert from 'node:assert/strict';
import { gzipSync } from 'node:zlib';

/** Minimal deterministic USTAR writer: regular files only, no executable scripts. */
export function sourceArchive(files) {
  const blocks = [];

  for (const [name, data] of files) {
    assert.ok(Buffer.byteLength(name) <= 100);
    const header = Buffer.alloc(512);

    header.write(name, 0, 100);

    for (const [offset, length, value] of [
      [100, 8, 0o644],
      [108, 8, 0],
      [116, 8, 0],
      [124, 12, data.length],
      [136, 12, 0],
    ]) {
      header.write(value.toString(8).padStart(length - 1, '0') + '\0', offset, length);
    }

    header.fill(32, 148, 156);
    header.write('0', 156);
    header.write('ustar\0', 257);
    header.write('00', 263);
    const checksum = header.reduce((sum, byte) => sum + byte, 0);

    header.write(checksum.toString(8).padStart(6, '0') + '\0 ', 148, 8);
    blocks.push(header, data, Buffer.alloc((512 - (data.length % 512)) % 512));
  }

  blocks.push(Buffer.alloc(1024));

  const archive = gzipSync(Buffer.concat(blocks), { level: 9 });

  // zlib stamps the host OS into the gzip header (RFC 1952 OS byte): 0x03 on Unix, 0x0a on Windows.
  // Pin it to 0xff ("unknown") so the same files produce the same immutable bytes on every platform.
  archive[9] = 0xff;

  return archive;
}
