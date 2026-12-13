import type { Source } from '../../../core/api/catalog.models.js';
import type { MihonSource } from '../../../core/api/mihon.models.js';

export function initialMihonSource(
  installed: readonly Pick<Source, 'id' | 'name'>[],
  original: Pick<MihonSource, 'name' | 'sourceId'> | undefined,
): string {
  const sourceId = original?.sourceId;

  if (sourceId && installed.some((source) => source.id === sourceId)) return sourceId;
  const name = original?.name.trim();
  const matches = name ? installed.filter((source) => source.name.trim() === name) : [];

  return (matches.length === 1 ? matches[0] : installed[0])?.id ?? '';
}
