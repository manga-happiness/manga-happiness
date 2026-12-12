import { expect, it } from 'vitest';
import { applicationSocketUrl, applicationUrl } from './application-url.js';

const prefixed = 'https://host/exemplo/';

it('resolves server paths against the document base, keeping its deployment prefix', () => {
  expect(applicationUrl('/api/library/entries/w-1/cover?v=2', prefixed)).toBe('https://host/exemplo/api/library/entries/w-1/cover?v=2');
  expect(applicationUrl('/interventions/i-1/browser?ticket=t', prefixed)).toBe('https://host/exemplo/interventions/i-1/browser?ticket=t');
  expect(applicationUrl('/api/downloads/d/cover', 'http://localhost:8080/')).toBe('http://localhost:8080/api/downloads/d/cover');
  expect(applicationUrl('/api/x', 'https://host/exemplo/server-library')).toBe('https://host/exemplo/api/x');
});

it('leaves values that are not application paths unchanged', () => {
  expect(applicationUrl('//evil.example/x', prefixed)).toBe('//evil.example/x');
  expect(applicationUrl('https://cdn.example/a.png', prefixed)).toBe('https://cdn.example/a.png');
});

it('opens WebSockets under the document base with the matching scheme', () => {
  expect(applicationSocketUrl('api/interventions/i-1/desktop?ticket=t', prefixed)).toBe(
    'wss://host/exemplo/api/interventions/i-1/desktop?ticket=t',
  );
  expect(applicationSocketUrl('api/interventions/i-1/desktop?ticket=t', 'http://127.0.0.1:8080/')).toBe(
    'ws://127.0.0.1:8080/api/interventions/i-1/desktop?ticket=t',
  );
});
