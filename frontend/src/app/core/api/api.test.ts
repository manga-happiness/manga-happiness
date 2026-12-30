import '@angular/compiler';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { NEVER, of } from 'rxjs';
import { expect, it } from 'vitest';
import { errorCodeMessage, errorMessage } from './api-errors.js';
import { CatalogApi } from './catalog-api.js';
import { request } from './http-request.js';
import { LibraryApi } from './library-api.js';
import { ReadingHistoryApi } from './reading-history-api.js';
import { SourceManagementApi } from './source-management-api.js';
import type { SourceInstallation, SourceOffer } from './source-management.models.js';
import { mangaRoute } from '../library/manga-route.js';

const error = (status: number, body?: unknown) => new HttpErrorResponse({ status, error: body });

it('maps public codes to translation keys without exposing private diagnostics', () => {
  expect(errorMessage(error(400, { code: 'INVALID_REQUEST' }))).toBe('errors.INVALID_REQUEST');
  expect(errorMessage(error(409, { code: 'CATALOG_EXPIRED' }))).toBe('catalog.expired');
  expect(errorMessage(error(404, { code: 'LIBRARY_NOT_FOUND' }))).toBe('library.notFound');
  expect(errorMessage(error(502, { code: 'INVALID_CHAPTER_LIST', message: 'source diagnostic' }))).toBe(
    'lifecycleErrors.INVALID_CHAPTER_LIST',
  );
  expect(errorMessage(error(422, { code: 'REPOSITORY_INDEX_NOT_FOUND', message: 'server diagnostic' }))).toBe(
    'lifecycleErrors.HTTP_NOT_FOUND',
  );
  expect(errorMessage(error(500, { code: 'UNRECOGNIZED', message: 'private diagnostic' }))).toBe('errors.generic');
  expect(errorMessage(error(0))).toBe('errors.connection');
  expect(errorMessage(new Error('technical diagnostic'))).toBe('errors.generic');
  expect(errorCodeMessage('HTTP_ERROR')).toBe('lifecycleErrors.HTTP_ERROR');
  expect(errorCodeMessage(null)).toBe('errors.generic');
});

it('tells an internal failure of the server from an answer that did not come from it', () => {
  const failure = (status: number) => ({ timestamp: '2026-12-29T00:00:00Z', status, error: 'Error', path: '/api/settings' });

  expect(errorMessage(error(500, failure(500)))).toBe('errors.serverFailure');
  expect(errorMessage(error(405, failure(405)))).toBe('errors.generic');
  expect(errorMessage(error(403, '<html>Blocked by the proxy</html>'))).toBe('errors.foreignResponse');
  expect(errorMessage(error(200, { error: new SyntaxError('Unexpected token'), text: '<html>Sign in</html>' }))).toBe(
    'errors.foreignResponse',
  );
  expect(errorMessage(error(500))).toBe('errors.generic');
});

it('uses only sanitized numeric upstream statuses for repository diagnostics', () => {
  for (const [httpStatus, key] of [
    [401, 'HTTP_UNAUTHORIZED'],
    [403, 'HTTP_FORBIDDEN'],
    [404, 'HTTP_NOT_FOUND'],
    [429, 'HTTP_RATE_LIMITED'],
  ]) {
    expect(errorMessage(error(502, { code: 'HTTP_ERROR', httpStatus, message: 'secret' }))).toBe(`lifecycleErrors.${key}`);
  }

  for (const httpStatus of [500, '404', null]) {
    expect(errorMessage(error(502, { code: 'HTTP_ERROR', httpStatus }))).toBe('lifecycleErrors.HTTP_ERROR');
  }
});

it('encodes textual identities, including unsigned 64-bit IDs, as separate segments', async () => {
  const calls: unknown[][] = [];
  const http = Object.fromEntries(
    ['get', 'post', 'put', 'delete'].map((method) => [
      method,
      (...args: unknown[]) => {
        calls.push([method, ...args]);

        return of({});
      },
    ]),
  );
  const injector = Injector.create({
    providers: [CatalogApi, LibraryApi, { provide: HttpClient, useValue: http }],
  });

  try {
    const id = '18446744073709551615?#';

    await injector.get(LibraryApi).add('source/a', id);
    await injector.get(LibraryApi).resolve('source/a', id);
    await injector.get(CatalogApi).details('source/a', 'id', true, 'DETAILS');
    expect(calls).toEqual([
      ['put', 'api/library/source%2Fa/18446744073709551615%3F%23', {}],
      ['get', 'api/library/resolve?source=source%2Fa&id=18446744073709551615%3F%23'],
      ['post', 'api/catalog/source%2Fa/id/details?forceRefresh=true&part=DETAILS', {}],
    ]);
    expect(mangaRoute('source/a', id)).toBe('/manga/source%2Fa/18446744073709551615%3F%23');
  } finally {
    injector.destroy();
  }
});

it('unsubscribes an aborted request and rejects with the abort reason', async () => {
  const controller = new AbortController();
  const pending = request(NEVER, controller.signal);

  controller.abort(new Error('superseded'));
  await expect(pending).rejects.toThrow('superseded');
  await expect(request(of('value'))).resolves.toBe('value');
});

it('keeps reading history requests relative to the application and encodes both kinds of cursor input', async () => {
  const calls: string[] = [];
  const http = {
    get: (path: string) => (calls.push(`GET ${path}`), of({ entries: [], nextCursor: null })),
    delete: (path: string) => (calls.push(`DELETE ${path}`), of(undefined)),
  };
  const injector = Injector.create({ providers: [ReadingHistoryApi, { provide: HttpClient, useValue: http }] });

  try {
    const history = injector.get(ReadingHistoryApi);

    await history.page(null);
    await history.page('v1:a/b?');
    await history.remove('lib/a');
    await history.clear();
    expect(calls).toEqual([
      'GET api/me/reading-history',
      'GET api/me/reading-history?cursor=v1%3Aa%2Fb%3F',
      'DELETE api/me/reading-history/lib%2Fa',
      'DELETE api/me/reading-history',
    ]);
  } finally {
    injector.destroy();
  }
});

it('forces a reinstall of the registered offer through its own route with the installed revision', async () => {
  const calls: unknown[][] = [];
  const http = { post: (...args: unknown[]) => (calls.push(['post', ...args]), of({})) };
  const injector = Injector.create({ providers: [SourceManagementApi, { provide: HttpClient, useValue: http }] });

  try {
    const offer = { id: 'offer-1', catalogRevision: 7 } as SourceOffer;

    await injector.get(SourceManagementApi).reinstall({ sourceId: 'pt.shared/x', revision: 'rev-3' } as SourceInstallation, offer);
    expect(calls).toEqual([
      [
        'post',
        'api/source-installations/pt.shared%2Fx/reinstall',
        { expectedRevision: 'rev-3', offerId: 'offer-1', catalogRevision: 7, operationId: expect.any(String) },
      ],
    ]);
  } finally {
    injector.destroy();
  }
});
