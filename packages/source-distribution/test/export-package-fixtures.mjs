import { createHash } from 'node:crypto';
import { mkdir, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { staticPackageCases, tarFixture } from './package-fixtures.ts';

const root = resolve(process.argv[2]);

await mkdir(root, { recursive: true });
const cases = [];

for (const { name, manifest, entries, accepted } of staticPackageCases()) {
  const bytes = tarFixture(entries);
  const hash = createHash('sha256').update(bytes).digest('hex');

  await writeFile(resolve(root, hash + '.tar.gz'), bytes);
  cases.push({ name, manifest, bytes: bytes.byteLength, hash, accepted });
}

await writeFile(resolve(root, 'cases.json'), JSON.stringify(cases));
