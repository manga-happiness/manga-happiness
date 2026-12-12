import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect, it } from 'vitest';

const app = fileURLToPath(new URL('../../../', import.meta.url));
const source = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

function templates(directory: string): string[] {
  return readdirSync(directory).flatMap((entry) => {
    const path = join(directory, entry);

    if (statSync(path).isDirectory()) {
      return templates(path);
    }

    return path.endsWith('.html') ? [path] : [];
  });
}

it('starts masked unless a caller asks otherwise, and reveals the value only after the first render', () => {
  const component = source('./password-field.ts');

  expect(component).toContain('readonly initiallyVisible = input(false);');
  expect(component).toMatch(/afterNextRender\(\(\) => \{[\s\S]*this\.initiallyVisible\(\) && field[\s\S]*field\.unmasked = true;/);
});

it('keeps the show and hide buttons keyboard reachable with translated names', () => {
  const template = source('./password-field.html');

  expect(template).toContain('[toggleMask]="true"');
  expect(template).toMatch(/<button\s+type="button"\s+class="mask-toggle"[\s\S]*'password\.show' \| translate/);
  expect(template).toMatch(/<button\s+type="button"\s+class="mask-toggle"[\s\S]*'password\.hide' \| translate/);
});

it('shows values initially only for webhook headers, leaving every password field masked', () => {
  const visible = templates(app).filter((path) => /<app-password-field[^>]*initiallyVisible/.test(readFileSync(path, 'utf8')));

  expect(visible.map((path) => path.replaceAll('\\', '/').split('/').at(-1))).toEqual(['webhook-editor.html']);
  expect(readFileSync(visible[0]!, 'utf8')).toMatch(/<app-password-field[^>]*autocomplete="off"/);
});
