import { SourceError } from '@manga-happiness/extractor-sdk';
import type { DistributionHeader } from '../models/distribution/distribution-header.js';

const transportHeaders = new Set([
  'host',
  'content-length',
  'connection',
  'transfer-encoding',
  'upgrade',
  'proxy-authorization',
  'proxy-connection',
  'te',
  'trailer',
  'keep-alive',
]);

export function validateDistributionHeaders(input: unknown): DistributionHeader[] {
  const invalid = () => new SourceError('INVALID_ARGUMENT', 'Invalid repository HTTP headers');

  if (!Array.isArray(input) || input.length > 32) {
    throw invalid();
  }

  const seen = new Set<string>();
  const result: DistributionHeader[] = [];
  let bytes = 0;

  for (const entry of input as unknown[]) {
    if (
      !entry ||
      typeof entry !== 'object' ||
      !('name' in entry) ||
      typeof entry.name !== 'string' ||
      !('value' in entry) ||
      typeof entry.value !== 'string'
    ) {
      throw invalid();
    }

    const name = entry.name.trim();
    const value = entry.value.trim();
    const key = name.toLowerCase();

    if (
      !/^[!#$%&'*+.^_\x60|~0-9A-Za-z-]+$/.test(name) ||
      name.length > 128 ||
      value.length > 8192 ||
      /[^\t\u0020-\u007e\u0080-\u00ff]/.test(entry.value) ||
      seen.has(key) ||
      transportHeaders.has(key)
    ) {
      throw invalid();
    }

    bytes += Buffer.byteLength(name) + Buffer.byteLength(value);

    if (bytes > 32768) {
      throw invalid();
    }

    seen.add(key);
    result.push({ name, value });
  }

  return result;
}
