import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';

const source = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

it('sticks to the bottom of the window and marks when it floats over the form', () => {
  const component = source('./save-bar.ts');
  const styles = source('./save-bar.scss');

  expect(styles).toMatch(/:host \{[^}]*position: sticky;[^}]*bottom: -1px;/);
  expect(component).toContain("host: { '[class.stuck]': 'stuck()' }");
  expect(component).toMatch(/new IntersectionObserver\(\(\[entry\]\) => this\.stuck\.set\(!!entry && entry\.intersectionRatio < 1\)/);
  expect(component).toContain('observer.disconnect()');
});

it('shows the divider and shadow only while floating', () => {
  const styles = source('./save-bar.scss');
  const [host] = styles.split(':host(.stuck)');

  expect(host).toContain('border-top: 1px solid transparent;');
  expect(host).not.toContain('box-shadow: 0');
  expect(styles).toMatch(/:host\(\.stuck\) \{[^}]*border-top-color: var\(--line\);[^}]*box-shadow:/);
});

it('keeps one primary save action reachable and wide enough on every screen', () => {
  const template = source('./save-bar.html');
  const styles = source('./save-bar.scss');

  expect(template).toMatch(/<button type="button" class="button primary" data-save-bar [^>]*\(click\)="save\.emit\(\)">/);
  expect(template).toContain("'common.save' | translate");
  expect(styles).toContain('min-block-size: 44px;');
  expect(styles).toMatch(/@media \(max-width: 640px\) \{\s*button \{\s*inline-size: 100%;/);
});
