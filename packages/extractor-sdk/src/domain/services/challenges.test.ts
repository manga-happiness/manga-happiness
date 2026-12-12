import { describe, expect, it } from 'vitest';
import { inspectChallenge } from './challenges.js';

const html = (body: string, status = 200) => new Response(body, { status, headers: { 'content-type': 'text/html; charset=UTF-8' } });

describe('Cloudflare challenge inspection', () => {
  it.each([
    ['the interstitial title', '<html><head><title>Just a moment...</title></head></html>'],
    ['challenge options', '<script>window._cf_chl_opt = { cType: "managed" };</script>'],
    ['challenge widgets', '<div id="cf-chl-widget-abc"></div>'],
    ['the challenge orchestrator', '<script src="/cdn-cgi/challenge-platform/h/b/orchestrate/chl_page/v1"></script>'],
  ])('rejects %s', async (_, body) => {
    await expect(inspectChallenge(html(body, 403), 'https://source.test/page')).rejects.toMatchObject({
      code: 'CHALLENGE',
      details: { url: 'https://source.test/page', status: 403 },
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
});
