import { describe, expect, it } from 'vitest';
import { inspectChallenge } from './challenges.js';
import { readSourceJson } from './source-json.js';

const html = (body: string, status = 200) => new Response(body, { status, headers: { 'content-type': 'text/html; charset=UTF-8' } });

describe('Cloudflare challenge inspection', () => {
  it.each([
    ['challenge options', '<script>window._cf_chl_opt = { cType: "managed" };</script>'],
    ['the challenge orchestrator', '<script src="/cdn-cgi/challenge-platform/h/b/orchestrate/chl_page/v1"></script>'],
  ])('rejects %s', async (_, body) => {
    await expect(inspectChallenge(html(body, 403), 'https://source.test/page')).rejects.toMatchObject({
      code: 'CHALLENGE',
      details: { url: 'https://source.test/page', status: 403, challengeSignal: 'interstitial' },
    });
  });

  it('keeps ordinary pages that prefetch Turnstile or load the Cloudflare beacon', async () => {
    const body =
      '<!doctype html><html><head><title>Projeto - Site</title>' +
      "<link rel='dns-prefetch' href='//challenges.cloudflare.com' />" +
      '<script src="https://challenges.cloudflare.com/turnstile/v0/api.js" async></script>' +
      '<script src="/cdn-cgi/challenge-platform/scripts/jsd/main.js"></script></head><body>content</body></html>';
    const result = await inspectChallenge(html(body), 'https://source.test/page');

    expect(result.status).toBe(200);
    expect(result.url).toBe('https://source.test/page');
    expect(await result.text()).toBe(body);
  });

  it.each([403, 429, 502, 503])('preserves HTTP %i on Cloudflare-branded error pages', async (status) => {
    const url = 'https://source.test/api';
    const body = '<html><title>Just a moment...</title><p>Access denied</p><div id="cf-chl-widget-abc" class="cf-turnstile"></div></html>';
    const response = await inspectChallenge(html(body, status), url);

    await expect(readSourceJson(response)).rejects.toMatchObject({ code: 'HTTP_ERROR', details: { url, status } });
  });

  it.each([
    '<!-- <script src="/cdn-cgi/challenge-platform/h/b/orchestrate/chl_page/v1"></script> -->',
    '<template><script>window._cf_chl_opt = {};</script></template>',
    '<script type="application/json">{"example":"window._cf_chl_opt = {}"}</script>',
    '<script>const example = "window._cf_chl_opt = {}";</script>',
    '<div data-example=\'<script src="/cdn-cgi/challenge-platform/h/b/orchestrate/chl_page/v1"></script>\'></div>',
  ])('keeps a 403 when the apparent challenge script is inert: %s', async (inert) => {
    const url = 'https://source.test/reader';
    const body = `<html><title>Forbidden</title><p>Access denied</p>${inert}</html>`;

    await expect(readSourceJson(html(body, 403), url)).rejects.toMatchObject({ code: 'HTTP_ERROR', details: { url, status: 403 } });
    const response = await inspectChallenge(html(body, 403), url);

    expect(await response.text()).toBe(body);
  });

  it('distinguishes an invalid JSON payload from a real interstitial with an incorrect content type', async () => {
    const headers = { 'content-type': 'application/json' };

    await expect(readSourceJson(new Response('<html>Served by Cloudflare</html>', { headers }))).rejects.toMatchObject({
      code: 'INVALID_RESPONSE',
    });
    await expect(readSourceJson(new Response('<html><script>window._cf_chl_opt = {};</script></html>', { headers }))).rejects.toMatchObject(
      { code: 'CHALLENGE', details: { challengeSignal: 'interstitial' } },
    );
    await expect(readSourceJson(new Response('{"message":"Cloudflare"}', { headers }))).resolves.toEqual({ message: 'Cloudflare' });
  });
});
