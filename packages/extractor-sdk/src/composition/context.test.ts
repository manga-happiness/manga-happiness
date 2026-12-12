import { describe, expect, it } from 'vitest';
import { createDefaultContext, resolveFilters, resolvePreferences } from '../index.js';
import type { FilterDefinition, PreferenceDefinition } from '../index.js';

describe('standalone injectable contexts and settings', () => {
  it('preserves a source quota across context/factory copies while honoring transport overrides', async () => {
    let now = 0;
    const calls: number[] = [];
    const context = createDefaultContext({
      clock: {
        now: () => now,
        async sleep(ms) {
          now += ms;
        },
      },
      http: {
        async request() {
          calls.push(now);

          return Response.json({});
        },
      },
    });

    await context.httpPolicies!.limit(context.http, context.clock, { requestsPerSecond: 2 }).request({ url: 'https://source.test/' });
    const next = createDefaultContext(context);

    await next.httpPolicies!.limit(next.http, next.clock, { requestsPerSecond: 2 }).request({ url: 'https://source.test/' });
    expect(calls).toEqual([0, 500]);
    let replacement = false;
    const overridden = createDefaultContext({
      ...context,
      http: {
        async request() {
          replacement = true;

          return Response.json({});
        },
      },
    });

    await overridden
      .httpPolicies!.limit(overridden.http, overridden.clock, { requestsPerSecond: 2 })
      .request({ url: 'https://source.test/' });
    expect(replacement).toBe(true);
    expect(calls).toHaveLength(2);
  });
  it('uses a controlled transport and clock without application globals', async () => {
    let now = 100;
    const requests: string[] = [];
    const preferences = { alternativeTitle: false };
    const context = createDefaultContext({
      clock: {
        now: () => now,
        async sleep(ms) {
          now += ms;
        },
      },
      preferences,
      http: {
        async request(input) {
          requests.push(input.url);

          return Response.json({ at: now });
        },
      },
    });

    preferences.alternativeTitle = true;
    await context.clock.sleep(500);
    expect(await (await context.http.request({ url: 'https://controlled.test/catalog' })).json()).toEqual({ at: 600 });
    expect(requests).toEqual(['https://controlled.test/catalog']);
    expect(context.preferences.alternativeTitle).toBe(false);
    expect(createDefaultContext().preferences).toEqual({});
    expect(createDefaultContext().http).not.toBe(createDefaultContext().http);
  });

  it('preserves false preferences instead of replacing them with enabled defaults', () => {
    const definitions: PreferenceDefinition[] = [
      { id: 'alternativeTitle', label: 'Alternative title', type: 'boolean', defaultValue: true },
    ];

    expect(resolvePreferences(definitions)).toEqual({ alternativeTitle: true });
    expect(resolvePreferences(definitions, JSON.parse('{"alternativeTitle":false}'))).toEqual({
      alternativeTitle: false,
    });
    expect(() => resolvePreferences(definitions, { alternativeTitle: 'false' })).toThrowError(
      expect.objectContaining({ code: 'INVALID_PREFERENCE' }),
    );
  });

  it('keeps serializable filter state separate from presentation and validates choices', () => {
    const definitions: FilterDefinition[] = [
      {
        id: 'genre',
        label: 'Genre',
        type: 'select',
        defaultValue: '',
        dynamic: true,
        choices: [{ value: 'action', label: 'Action' }],
      },
      {
        id: 'sort',
        label: 'Sort',
        type: 'sort',
        defaultValue: { key: 'views', direction: 'desc' },
        choices: [{ value: 'views', label: 'Views' }],
      },
    ];
    const restored = JSON.parse(JSON.stringify(definitions)) as FilterDefinition[];

    expect(resolveFilters(restored, { genre: 'action' })).toEqual({
      genre: 'action',
      sort: { key: 'views', direction: 'desc' },
    });
    expect(() => resolveFilters(restored, { genre: 'missing' })).toThrowError(expect.objectContaining({ code: 'INVALID_FILTER' }));
    expect(() => resolveFilters(restored, { secret: true })).toThrow();
  });
});
