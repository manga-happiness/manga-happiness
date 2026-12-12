import {
  IMAGE_CONVERSION_QUALITY,
  IMAGE_SOURCE_FORMATS,
  qualityApplies,
  sourceFormatsInOrder,
} from '../../../core/api/automation.models.js';
import type { ImageConversionFormat, ImageSourceFormat } from '../../../core/api/automation.models.js';
import { IMAGE_CONSUMERS } from '../../../core/api/real-time-conversion.models.js';
import type {
  ImageConsumer,
  ImageOrigin,
  RealTimeConversionRule,
  RealTimeConversionRuleEdit,
} from '../../../core/api/real-time-conversion.models.js';

/**
 * One rule of the "Imagens" tab as it is edited. The quality and the filter are remembered while
 * the target takes none ("Não converter", or PNG for the quality), and sent only when it does.
 */
export interface RealTimeRuleDraft {
  /** Stable key of the row: the rule id, or a local key until the rule is saved. */
  readonly key: string;
  readonly id: string | null;
  readonly enabled: boolean;
  readonly consumers: readonly ImageConsumer[];
  readonly origin: ImageOrigin;
  readonly format: ImageConversionFormat | null;
  readonly quality: number | null;
  readonly sourceFormats: readonly ImageSourceFormat[];
  /** The filter still follows the target (every format but it) until the administrator edits it. */
  readonly filterFollowsTarget: boolean;
  /** The saved rule is active but never effective, as the server computed it. */
  readonly unused: boolean;
}

/** The target a new rule starts with: JPEG, the most compatible one. */
export const NEW_RULE_FORMAT: ImageConversionFormat = 'JPEG';

/** Every format of the filter except the target, as a new rule starts. */
export function sourceFormatsExcept(target: ImageConversionFormat | null): ImageSourceFormat[] {
  return IMAGE_SOURCE_FORMATS.filter((format) => format !== target);
}

/** "Todos" is checked while every existing consumer is. */
export function coversAllConsumers(consumers: readonly ImageConsumer[]): boolean {
  return IMAGE_CONSUMERS.every((consumer) => consumers.includes(consumer));
}

/** The consumers in the order the screen lists them. */
export function consumersInOrder(consumers: Iterable<ImageConsumer>): ImageConsumer[] {
  const chosen = new Set(consumers);

  return IMAGE_CONSUMERS.filter((consumer) => chosen.has(consumer));
}

/** A rule as the server answered it, ready to be edited. */
export function ruleDraft(rule: RealTimeConversionRule): RealTimeRuleDraft {
  return {
    key: rule.id,
    id: rule.id,
    enabled: rule.enabled,
    consumers: consumersInOrder(rule.consumers),
    origin: rule.origin,
    format: rule.format,
    quality: rule.quality ?? IMAGE_CONVERSION_QUALITY.default,
    sourceFormats: rule.sourceFormats === null ? sourceFormatsExcept(rule.format) : sourceFormatsInOrder(rule.sourceFormats),
    // A rule saved without a filter ("Não converter") still starts it from the target chosen later.
    filterFollowsTarget: rule.sourceFormats === null,
    unused: rule.unused,
  };
}

/** A new rule: active, every existing consumer, every origin, JPEG 100 from every other format. */
export function newRuleDraft(key: string): RealTimeRuleDraft {
  return {
    key,
    id: null,
    enabled: true,
    consumers: [...IMAGE_CONSUMERS],
    origin: 'ALL',
    format: NEW_RULE_FORMAT,
    quality: IMAGE_CONVERSION_QUALITY.default,
    sourceFormats: sourceFormatsExcept(NEW_RULE_FORMAT),
    filterFollowsTarget: true,
    unused: false,
  };
}

/** Chooses another target; a filter still following the target (or empty) becomes every format but it. */
export function retarget(draft: RealTimeRuleDraft, format: ImageConversionFormat | null): RealTimeRuleDraft {
  const follows = draft.filterFollowsTarget || draft.sourceFormats.length === 0;

  return {
    ...draft,
    format,
    sourceFormats: follows && format !== null ? sourceFormatsExcept(format) : draft.sourceFormats,
    filterFollowsTarget: follows,
  };
}

/** The rule as it is saved: quality only for JPEG and WebP, a filter only for a target that converts. */
export function ruleEdit(draft: RealTimeRuleDraft): RealTimeConversionRuleEdit {
  return {
    id: draft.id,
    enabled: draft.enabled,
    consumers: consumersInOrder(draft.consumers),
    origin: draft.origin,
    format: draft.format,
    quality: qualityApplies(draft.format) ? draft.quality : null,
    sourceFormats: draft.format === null ? null : sourceFormatsInOrder(draft.sourceFormats),
  };
}
