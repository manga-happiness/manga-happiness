import { expect, it } from 'vitest';
import { trackerRedirects } from './tracker-redirects.js';

it('lists the callback under the document base and the public base, prefix included', () => {
  expect(trackerRedirects('anilist', 'https://host/exemplo/', 'https://host/exemplo')).toEqual([
    { url: 'https://host/exemplo/trackers/callback/anilist', kinds: ['current', 'public'] },
  ]);
  expect(trackerRedirects('anilist', 'http://192.168.0.2:8080/exemplo/', 'https://host/exemplo')).toEqual([
    { url: 'http://192.168.0.2:8080/exemplo/trackers/callback/anilist', kinds: ['current'] },
    { url: 'https://host/exemplo/trackers/callback/anilist', kinds: ['public'] },
  ]);
});

it('keeps the root callback when there is no prefix', () => {
  expect(trackerRedirects('myanimelist', 'http://localhost:8080/', null)).toEqual([
    { url: 'http://localhost:8080/trackers/callback/myanimelist', kinds: ['current'] },
  ]);
});
