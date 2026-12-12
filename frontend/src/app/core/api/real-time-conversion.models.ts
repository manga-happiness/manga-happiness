import type { ImageConversionFormat, ImageSourceFormat } from './automation.models.js';

/**
 * The consumers a real-time conversion rule can cover. "Todos" is only a shortcut of the screen
 * that checks the consumers listed here; it is never saved, so a consumer added later is never
 * covered by an existing rule.
 */
export const IMAGE_CONSUMERS = ['WEB_READER', 'READING_API', 'OPDS'] as const;

export type ImageConsumer = (typeof IMAGE_CONSUMERS)[number];

/** Which images a rule covers: every image, only downloaded chapters or only online reading. */
export const IMAGE_ORIGINS = ['ALL', 'DOWNLOADED_ONLY', 'ONLINE_ONLY'] as const;

export type ImageOrigin = (typeof IMAGE_ORIGINS)[number];

/** The default and minimum of the simultaneous real-time conversions; the maximum comes from the server. */
export const REAL_TIME_CONVERSION_SLOTS = { min: 1, default: 2 } as const;

/**
 * One rule of the ordered list, as the server answers it. `format` null is "Não converter" (no
 * quality and no filter); `quality` is set only for JPEG and WebP. `unused` says the domain found
 * the rule active but never effective for any consumer and origin it covers.
 */
export interface RealTimeConversionRule {
  id: string;
  revision: string;
  enabled: boolean;
  consumers: ImageConsumer[];
  origin: ImageOrigin;
  format: ImageConversionFormat | null;
  quality: number | null;
  sourceFormats: ImageSourceFormat[] | null;
  unused: boolean;
}

/**
 * The rules (in their order), the simultaneous conversions allowed and their maximum, and whether the
 * images inside whole CBZ files delivered by OPDS follow the OPDS rule too.
 */
export interface RealTimeConversionRules {
  revision: string;
  slots: number;
  maxSlots: number;
  rules: RealTimeConversionRule[];
  convertOpdsArchives: boolean;
}

/** One rule as it is saved; `id` null creates it. */
export interface RealTimeConversionRuleEdit {
  id: string | null;
  enabled: boolean;
  consumers: ImageConsumer[];
  origin: ImageOrigin;
  format: ImageConversionFormat | null;
  quality: number | null;
  sourceFormats: ImageSourceFormat[] | null;
}

/** The whole list, saved against the revision it was read with; the order of `rules` is the rule order. */
export interface RealTimeConversionSave {
  revision: string;
  slots: number;
  rules: RealTimeConversionRuleEdit[];
  convertOpdsArchives: boolean;
}
