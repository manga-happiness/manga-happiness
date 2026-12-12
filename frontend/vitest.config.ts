import { readFileSync, readdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vitest/config';

const root = fileURLToPath(new URL('.', import.meta.url));

const tests = readdirSync(`${root}src`, { recursive: true, encoding: 'utf8' })
  .map((file) => `src/${file.replaceAll('\\', '/')}`)
  .filter((file) => file.endsWith('.test.ts'));
// A file that replaces modules with `vi.mock` needs a fresh module cache, so it keeps the default isolation.
const mocking = tests.filter((file) => readFileSync(`${root}${file}`, 'utf8').includes('vi.mock('));

export default defineConfig({
  test: {
    projects: [
      // Almost all of the suite's time is importing the same modules once per file; these files share them.
      { extends: true, test: { name: 'shared', include: ['src/**/*.test.ts'], exclude: mocking, isolate: false } },
      { extends: true, test: { name: 'isolated', include: mocking } },
    ],
  },
});
