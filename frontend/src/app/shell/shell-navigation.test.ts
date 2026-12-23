import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import english from '../../i18n/en-us.json';
import portuguese from '../../i18n/pt-br.json';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const shell = read('./shell.html');
const nav = shell.slice(shell.indexOf('<nav'), shell.indexOf('</nav>'));
const mobile = shell.slice(shell.indexOf('<nav class="mobile-nav"'), shell.indexOf('language.loadError()'));
const mobileCurator = block(mobile, 'curator()');
const more = mobile.slice(mobile.indexOf('<dialog'), mobile.indexOf('</dialog>'));
const bar = mobile.slice(0, mobile.indexOf('<dialog'));
const moreCurator = block(more, 'curator()');

/** The text inside the first `@if (<condition>) { ... }` block of [source], braces balanced. */
function block(source: string, condition: string): string {
  const start = source.indexOf(`@if (${condition}) {`);

  if (start < 0) {
    return '';
  }

  let depth = 0;

  for (let index = source.indexOf('{', start); index < source.length; index++) {
    if (source[index] === '{' && source[index + 1] !== '{' && source[index - 1] !== '{') {
      depth++;
    } else if (source[index] === '}' && source[index + 1] !== '}' && source[index - 1] !== '}') {
      depth--;

      if (depth === 0) {
        return source.slice(start, index + 1);
      }
    }
  }

  return source.slice(start);
}

describe('shell navigation by role', () => {
  const destinations = (markup: string) => [...markup.matchAll(/routerLink="([^"]+)"/g)].map((link) => link[1]);
  const personal = ['/history', '/my-categories', '/preferences'];
  const curation = ['/server-categories', '/server-library', '/downloads', '/import/chapters', '/interventions', '/library-update-errors'];
  const administration = ['/users', '/logs', '/settings'];
  const barDestinations = ['/my-library', '/updates', '/history'];

  it('orders personal, curator and administrator links on desktop', () => {
    expect(destinations(nav)).toEqual([...barDestinations, ...personal.slice(1), '/sources', ...curation, ...administration]);
    expect(destinations(block(nav, 'curator()'))).toEqual(['/sources', ...curation]);
    expect(destinations(block(nav, 'admin()'))).toEqual(administration);
    expect(block(nav, 'curator()')).toContain("'shell.curation'");
    expect(block(nav, 'admin()')).toContain("'shell.administration'");
  });

  it('puts Sources in the mobile bar and groups the other options by role under More', () => {
    expect(destinations(bar)).toEqual([...barDestinations, '/sources']);
    expect(destinations(mobileCurator)).toEqual(['/sources']);
    expect(destinations(more)).toEqual([...personal, ...curation, ...administration]);
    expect(destinations(moreCurator)).toEqual(curation);
    const moreAdmin = block(more, 'admin()');

    expect(destinations(moreAdmin)).toEqual(administration);
    expect(more.match(/class="mobile-more-divider"/g)).toHaveLength(2);
    expect(moreCurator).toContain('class="mobile-more-divider"');
    expect(moreAdmin).toContain('class="mobile-more-divider"');
    expect(moreCurator).toContain('<svg lucideLibrary ');
    expect(moreCurator).toContain('<svg lucideTag ');
    expect(more).toContain('<svg lucideTags ');
    expect(bar).toContain('class="mobile-more-button"');
  });

  it('counts the works with update errors in both menus and omits the count at zero', () => {
    for (const menu of [block(nav, 'curator()'), moreCurator]) {
      const count = block(menu, 'runtime.updateErrors()');

      expect(count).toContain('{{ runtime.updateErrors() | uiNumber }}');
      expect(menu.replace(count, '')).not.toContain('runtime.updateErrors()');
    }

    expect(read('../app.routes.ts')).toMatch(/path: 'library-update-errors',\s+canActivate: \[curator\]/);
  });

  it('keeps history and updates available to readers and protects sources and logs', () => {
    const routes = read('../app.routes.ts');

    expect(routes).toMatch(/path: 'history',\s+canActivate: \[reader\]/);
    expect(routes).toMatch(/path: 'updates',\s+canActivate: \[reader\]/);
    expect(routes).toMatch(/path: 'sources\/search',\s+canActivate: \[curator\]/);
    expect(routes).toMatch(/path: 'search\/:sourceId\/:mangaId',\s+canActivate: \[curator\]/);
    expect(routes).toMatch(/path: 'logs',\s+canActivate: \[admin\]/);
    expect(portuguese['logs.navigation']).toBe('Logs');
    expect(english['logs.navigation']).toBe('Logs');
  });

  it('names server settings apart from Preferências in both languages', () => {
    expect(english['shell.text10']).toBe('Server settings');
    expect(english['shell.text11']).toBe('Server settings');
    expect(english['settings.text02']).toBe('Server settings');
    expect(portuguese['shell.text10']).toBe('Configurações do servidor');
    expect(portuguese['settings.text02']).toBe('Configurações do servidor');
    expect(english['preferences.navigation']).toBe('Preferences');
    expect(portuguese['preferences.navigation']).toBe('Preferências');
  });

  it('offers the account and Preferências in the user menu', () => {
    const menu = shell.slice(shell.indexOf('id="user-menu-items"'));

    expect(menu).toContain('routerLink="/account"');
    expect(menu).toContain('routerLink="/preferences"');
  });
});

describe('catalog actions by role', () => {
  it('offers the personal library button before Trackers and keeps reading available to every role on library works', () => {
    const page = read('../features/library/manga-page/manga-page.html');
    const details = read('../features/catalog/manga-details/manga-details.html');
    const action = details.indexOf('<ng-content select="[workCategories]"');

    expect(action).toBeGreaterThan(-1);
    expect(action).toBeLessThan(details.indexOf('#trackersButton'));
    expect(page).toContain('ngProjectAs="[workCategories]"');
    expect(page).toContain("'library.removePersonal' : 'library.addPersonal'");
    expect(page).toContain('(click)="togglePersonal()"');
    expect(page).toContain('[editable]="curator()"');
    expect(details).toContain('readRoute(chapter)');
    expect(block(details, 'editable()')).not.toContain('readRoute');
  });

  it('offers reading completed downloads in the downloads list', () => {
    const downloads = read('../features/downloads/downloads-page/downloads-page.html');

    expect(block(downloads, 'readable(job)')).toContain('[routerLink]="reader(job)"');
  });
});
