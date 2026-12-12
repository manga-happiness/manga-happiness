import { readFile, writeFile } from 'node:fs/promises';
import { randomBytes } from 'node:crypto';

// The key of the secrets in business SQLite, passed by Compose as MANGA_SECRETS_KEY.
// Keep it out of the database backups: without it the saved secrets cannot be read.
const environment = new URL('../infra/.env', import.meta.url);
const existing = await readFile(environment, 'utf8').catch((error) => {
  if (error.code === 'ENOENT') {
    return '';
  }

  throw error;
});

if (/^MANGA_SECRETS_KEY=\S+/m.test(existing)) {
  process.stdout.write('Kept the existing secrets key.\n');
} else {
  const separator = existing && !existing.endsWith('\n') ? '\n' : '';

  await writeFile(environment, `${existing}${separator}MANGA_SECRETS_KEY=${randomBytes(32).toString('base64')}\n`, { mode: 0o600 });
  process.stdout.write('Created the secrets key in infra/.env.\n');
}
