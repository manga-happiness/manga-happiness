import { dirname, resolve } from 'node:path';
import { link, mkdir, unlink } from 'node:fs/promises';
import { createWriteStream } from 'node:fs';
import { pipeline } from 'node:stream/promises';
import { Readable } from 'node:stream';
import type { ReadableStream as NodeReadableStream } from 'node:stream/web';
import type { ImageResponse } from '@manga-happiness/extractor-sdk';

export async function writeImage(image: ImageResponse, output: string): Promise<{ path: string; contentType: string; bytes: number }> {
  const path = resolve(output);
  const part = `${path}.part`;

  await mkdir(dirname(path), { recursive: true });
  let created = false;

  try {
    const destination = createWriteStream(part, { flags: 'wx' });

    destination.once('open', () => {
      created = true;
    });
    let bytes = 0;

    await pipeline(
      Readable.fromWeb(image.body as unknown as NodeReadableStream<Uint8Array>),
      async function* (source) {
        for await (const chunk of source) {
          bytes += chunk.byteLength;
          yield chunk;
        }
      },
      destination,
    );

    if (image.contentLength !== undefined && image.contentLength !== bytes) {
      throw new Error('Incomplete image transfer');
    }

    // An atomic hard link refuses to overwrite an existing output.
    await link(part, path);
    await unlink(part);
    created = false;

    return { path, contentType: image.contentType, bytes };
  } catch (error) {
    await image.cancel(error).catch(() => {});

    if (created) {
      await unlink(part).catch(() => {});
    }

    throw error;
  }
}
