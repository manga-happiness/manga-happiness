import { lstat, readdir, readFile, realpath, unlink, writeFile } from 'node:fs/promises';
import { extname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { promisify } from 'node:util';
import { brotliCompress, constants, gzip } from 'node:zlib';

const browserOutput = fileURLToPath(new URL('../frontend/dist/browser', import.meta.url));
const textExtensions = new Set(['.html', '.js', '.mjs', '.css', '.json', '.map', '.webmanifest', '.svg', '.txt', '.xml', '.md']);
const encoders = [
  ['.br', promisify(brotliCompress), { params: { [constants.BROTLI_PARAM_QUALITY]: 11 } }],
  ['.gz', promisify(gzip), { level: 9 }],
];

async function* textFiles(directory) {
  for (const name of await readdir(directory)) {
    const path = join(directory, name);
    const entry = await lstat(path);

    if (entry.isDirectory()) {
      yield* textFiles(path);
    } else if (!entry.isFile()) {
      throw new Error(`Invalid frontend output: ${path}`);
    } else if (textExtensions.has(extname(name).toLowerCase())) {
      yield [path, entry.size];
    }
  }
}

export async function precompressFrontend(directory = browserOutput) {
  const root = resolve(directory);

  if ((await realpath(root)) !== root || !(await lstat(root)).isDirectory()) {
    throw new Error(`Invalid frontend output directory: ${root}`);
  }

  // Check the whole tree before writing any sibling representation.
  const files = await Array.fromAsync(textFiles(root));

  for (const [path, size] of files) {
    const original = size >= 1024 ? await readFile(path) : null;

    for (const [extension, compress, options] of encoders) {
      const variantPath = path + extension;
      const variant = original && (await compress(original, options));

      try {
        await unlink(variantPath);
      } catch (error) {
        if (error.code !== 'ENOENT') throw error;
      }

      if (variant && variant.length < original.length) {
        await writeFile(variantPath, variant, { flag: 'wx' });
      }
    }
  }
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  await precompressFrontend();
}
