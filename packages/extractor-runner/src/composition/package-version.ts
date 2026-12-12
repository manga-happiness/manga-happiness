import { existsSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

/** Version of the nearest `package.json` above this module, in the workspace and in a release bundle. */
export function packageVersion(from: string = import.meta.url): string {
  for (let directory = dirname(fileURLToPath(from)); ; directory = dirname(directory)) {
    const file = join(directory, 'package.json');

    if (existsSync(file)) {
      return (JSON.parse(readFileSync(file, 'utf8')) as { version: string }).version;
    }

    if (dirname(directory) === directory) {
      return '0.0.0';
    }
  }
}
