import type { CategoryRule } from './categories.models.js';

export const WEBHOOK_EVENTS = [
  'chapters.discovered',
  'download.started',
  'download.finished',
  'download.completed_in_my_library',
  'new_chapter.downloaded',
  'intervention.required',
] as const;

export type WebhookEvent = (typeof WEBHOOK_EVENTS)[number];

export const WEBHOOK_METHODS = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE'] as const;

export type WebhookMethod = (typeof WEBHOOK_METHODS)[number];

export interface WebhookHeader {
  name: string;
  value: string;
}

/** A webhook as its owner edits it, header values included. */
export interface WebhookForm {
  name: string;
  enabled: boolean;
  method: WebhookMethod;
  url: string;
  headers: WebhookHeader[];
  /** Null sends no body. */
  body: string | null;
  events: WebhookEvent[];
  rule: CategoryRule;
}

export interface Webhook extends WebhookForm {
  id: string;
}

/** A webhook as listings show it: header names only. */
export interface WebhookSummary {
  id: string;
  name: string;
  enabled: boolean;
  method: WebhookMethod;
  url: string;
  headerNames: string[];
  hasBody: boolean;
  events: WebhookEvent[];
}

export interface RenderedRequest {
  method: string;
  url: string;
  headers: WebhookHeader[];
  body: string | null;
}

export type DeliveryState = 'PENDING' | 'IN_FLIGHT' | 'SENT' | 'FAILED';

export interface WebhookDelivery {
  id: string;
  event: string;
  test: boolean;
  state: DeliveryState;
  attempts: number;
  httpStatus: number | null;
  errorCode: string | null;
  createdAt: number;
  updatedAt: number;
}

export interface WebhookOverview {
  owner: string;
  webhook: WebhookSummary;
  lastState: DeliveryState | null;
  lastAt: number | null;
}

/** The template variables of each event, shown as hints in the editor. */
export const WEBHOOK_VARIABLES: Record<WebhookEvent, readonly string[]> = {
  'chapters.discovered': [
    'event',
    'trigger',
    'timestamp',
    'owner.username',
    'delivery.id',
    'work.title',
    'work.link',
    'work.sourceId',
    'work.libraryId',
    'count',
    '#chapters',
    'name',
    'number',
    'link',
    '/chapters',
  ],
  'download.started': [
    'event',
    'trigger',
    'timestamp',
    'owner.username',
    'delivery.id',
    'work.title',
    'work.link',
    'download.status',
    'download.chapterName',
    'download.chapterNumber',
    'download.origin',
    'download.link',
  ],
  'download.finished': [
    'event',
    'trigger',
    'timestamp',
    'owner.username',
    'delivery.id',
    'work.title',
    'work.link',
    'download.status',
    'download.chapterName',
    'download.chapterNumber',
    'download.origin',
    'download.error',
    'download.link',
  ],
  'download.completed_in_my_library': [
    'event',
    'trigger',
    'timestamp',
    'owner.username',
    'delivery.id',
    'work.title',
    'work.link',
    'download.status',
    'download.chapterName',
    'download.chapterNumber',
    'download.origin',
    'download.error',
    'download.link',
  ],
  'new_chapter.downloaded': [
    'event',
    'trigger',
    'timestamp',
    'owner.username',
    'delivery.id',
    'work.title',
    'work.link',
    'download.chapterName',
    'download.chapterNumber',
    'download.link',
  ],
  'intervention.required': [
    'event',
    'timestamp',
    'owner.username',
    'delivery.id',
    'intervention.sourceId',
    'intervention.reason',
    'intervention.link',
  ],
};

export type WebhookPreset = 'blank' | 'ntfy' | 'homeAssistant' | 'json';

export const WEBHOOK_PRESETS: readonly WebhookPreset[] = ['blank', 'ntfy', 'homeAssistant', 'json'];

/** The starting form of a preset; capitalized placeholders are for the user to replace. */
export function webhookPreset(preset: WebhookPreset): WebhookForm {
  const base: WebhookForm = {
    name: '',
    enabled: true,
    method: 'POST',
    url: '',
    headers: [],
    body: null,
    events: [],
    rule: { include: [], exclude: [] },
  };

  switch (preset) {
    case 'ntfy':
      return {
        ...base,
        name: 'ntfy',
        url: 'https://NTFY_HOST/TOPIC',
        headers: [
          { name: 'Title', value: '{{#work.title}}{{work.title}}{{/work.title}}{{^work.title}}Manga Happiness{{/work.title}}' },
          { name: 'Click', value: '{{work.link}}{{intervention.link}}' },
          { name: 'Authorization', value: 'Bearer NTFY_TOKEN' },
        ],
        body: '{{#chapters}}{{name}}\n{{/chapters}}{{#download}}{{download.chapterName}}: {{download.status}}\n{{/download}}{{#intervention}}{{intervention.sourceId}}: {{intervention.reason}}{{/intervention}}',
        events: ['chapters.discovered', 'intervention.required'],
      };
    case 'homeAssistant':
      // A Home Assistant automation with a webhook trigger; its fields arrive as trigger.json.
      // The "\\n" stay escaped in the JSON string, the values are escaped by the server.
      return {
        ...base,
        name: 'Home Assistant',
        url: 'http://HOME_ASSISTANT_HOST:8123/api/webhook/WEBHOOK_ID',
        headers: [{ name: 'Content-Type', value: 'application/json' }],
        body:
          '{"event":"{{event}}",' +
          '"title":"{{#work.title}}{{work.title}}{{/work.title}}{{^work.title}}Manga Happiness{{/work.title}}",' +
          '"message":"{{#chapters}}{{name}}\\n{{/chapters}}{{#download}}{{download.chapterName}}: {{download.status}}\\n{{/download}}' +
          '{{#intervention}}{{intervention.sourceId}}: {{intervention.reason}}{{/intervention}}",' +
          '"link":"{{work.link}}{{intervention.link}}","count":"{{count}}","timestamp":"{{timestamp}}"}',
        events: ['chapters.discovered', 'new_chapter.downloaded', 'intervention.required'],
      };
    case 'json':
      return {
        ...base,
        name: 'JSON',
        url: 'https://HOOK_HOST/PATH',
        headers: [{ name: 'Content-Type', value: 'application/json' }],
        body: '{"event":"{{event}}","work":"{{work.title}}","link":"{{work.link}}{{intervention.link}}","at":"{{timestamp}}"}',
        events: ['chapters.discovered'],
      };
    default:
      return base;
  }
}
