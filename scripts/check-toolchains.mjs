import { readFile } from 'node:fs/promises';

const { engines } = JSON.parse(await readFile(new URL('../package.json', import.meta.url), 'utf8'));

if (process.versions.node !== engines.node) {
  throw new Error(`Node ${engines.node} required; received ${process.versions.node}`);
}

const npmVersion = process.env.npm_config_user_agent?.match(/npm\/([^ ]+)/)?.[1];

if (npmVersion !== engines.npm) {
  throw new Error(`npm ${engines.npm} required; received ${npmVersion ?? 'no npm launcher'}`);
}

console.log(`Node ${process.versions.node}; npm ${npmVersion}`);
