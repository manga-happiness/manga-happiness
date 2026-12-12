import { mkdir, writeFile } from 'node:fs/promises';
import { messages, schemas } from './schemas.js';
import { PROTOCOL_MAJOR } from './types.js';

const directory = new URL(`./schema/v${PROTOCOL_MAJOR}/`, import.meta.url);

await mkdir(directory, { recursive: true });

for (const [name, schema] of Object.entries(schemas)) {
  await writeFile(new URL(`${name}.json`, directory), JSON.stringify(schema, null, 2) + '\n');
}

await writeFile(new URL('./messages.json', import.meta.url), JSON.stringify(messages, null, 2) + '\n');
