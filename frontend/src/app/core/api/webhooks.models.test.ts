import { describe, expect, it } from 'vitest';
import { WEBHOOK_EVENTS, WEBHOOK_PRESETS, WEBHOOK_VARIABLES, webhookPreset } from './webhooks.models.js';

describe('webhook presets', () => {
  it('starts every preset enabled, with no category rule and only declared events', () => {
    for (const preset of WEBHOOK_PRESETS) {
      const form = webhookPreset(preset);

      expect(form.enabled).toBe(true);
      expect(form.rule).toEqual({ include: [], exclude: [] });
      expect(form.events.every((event) => WEBHOOK_EVENTS.includes(event))).toBe(true);
    }
  });

  it('leaves the blank preset empty and without a body', () => {
    expect(webhookPreset('blank')).toMatchObject({ name: '', url: '', headers: [], body: null, events: [] });
  });

  it('builds the ntfy preset for chapters and interventions, with placeholders to replace', () => {
    const form = webhookPreset('ntfy');

    expect(form.url).toBe('https://NTFY_HOST/TOPIC');
    expect(form.events).toEqual(['chapters.discovered', 'intervention.required']);
    expect(form.headers.map((header) => header.name)).toEqual(['Title', 'Click', 'Authorization']);
    expect(form.body).toContain('{{#intervention}}');
  });

  it('builds the Home Assistant preset for a webhook trigger, with a JSON body', () => {
    const form = webhookPreset('homeAssistant');

    expect(form.url).toBe('http://HOME_ASSISTANT_HOST:8123/api/webhook/WEBHOOK_ID');
    expect(form.method).toBe('POST');
    expect(form.headers).toEqual([{ name: 'Content-Type', value: 'application/json' }]);
    expect(form.events).toEqual(['chapters.discovered', 'new_chapter.downloaded', 'intervention.required']);

    // Without its tags the template is still a JSON object, so the server's JSON escaping keeps it valid.
    const skeleton = JSON.parse(form.body!.replaceAll(/\{\{[^}]*\}\}/g, ''));

    expect(Object.keys(skeleton)).toEqual(['event', 'title', 'message', 'link', 'count', 'timestamp']);
  });

  it('returns a new form on each call, so edits never leak into the next preset', () => {
    const first = webhookPreset('ntfy');

    first.headers.push({ name: 'X-Extra', value: '1' });
    expect(webhookPreset('ntfy').headers).toHaveLength(3);
  });

  it('declares the template variables of every event', () => {
    for (const event of WEBHOOK_EVENTS) {
      expect(WEBHOOK_VARIABLES[event]).toContain('event');
      expect(WEBHOOK_VARIABLES[event]).toContain('owner.username');
    }
  });
});
