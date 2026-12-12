import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect, it } from 'vitest';

const source = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const features = fileURLToPath(new URL('../../../features/', import.meta.url));

function templates(directory: string): string[] {
  return readdirSync(directory).flatMap((entry) => {
    const path = join(directory, entry);

    return statSync(path).isDirectory() ? templates(path) : path.endsWith('.html') ? [path] : [];
  });
}

it('is a titled region whose heading carries no icon and whose anchor takes focus', () => {
  const component = source('./settings-section.ts');
  const template = source('./settings-section.html');

  expect(component).toContain("class: 'panel'");
  expect(component).toContain("role: 'region'");
  expect(component).toContain("'[attr.aria-labelledby]': 'headingId()'");
  expect(component).toContain("'[attr.id]': 'anchor() || null'");
  expect(component).toContain("'[attr.tabindex]': 'anchor() ? -1 : null'");
  expect(template).toContain('<h3 [id]="headingId()">{{ heading() }}</h3>');
  expect(template).not.toMatch(/svg|lucide/);
});

it('is the only panel with a title in the settings and preferences screens', () => {
  for (const folder of ['settings', 'preferences']) {
    // The tracker callback is a page of its own, outside the preferences navigation.
    for (const path of templates(join(features, folder)).filter((file) => !file.includes('tracker-callback'))) {
      const template = readFileSync(path, 'utf8');

      expect(template, path).not.toMatch(/<section class="panel/);
      expect(template, path).not.toContain('section-icon');
    }
  }
});
