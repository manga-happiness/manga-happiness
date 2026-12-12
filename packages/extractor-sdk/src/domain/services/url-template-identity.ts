import type { LocalChapterMatch } from '../models/catalog/local-chapter-match.js';
import { SourceError } from '../models/source/source-error.js';
import type { UpstreamIdentity } from '../models/source/upstream-identity.js';

const marker = /\{(mangaId|chapterId)\}/g;
const component = '[^\\s/?#{}]+';
const special = /[.*+?^${}()|[\]\\]/g;

type Ids = { mangaId?: string; chapterId?: string };

function compileTemplate(template: string, required: keyof Ids) {
  const parts = template.split(marker);
  const markers = parts.filter((_, index) => index % 2 === 1);

  if (
    !markers.includes(required) ||
    new Set(markers).size !== markers.length ||
    (required === 'mangaId' && markers.length !== 1) ||
    /[{}]/.test(parts.filter((_, index) => index % 2 === 0).join(''))
  ) {
    throw new SourceError('INVALID_ARGUMENT', 'Invalid upstream URL template');
  }

  const pattern = new RegExp(
    '^' + parts.map((part, index) => (index % 2 === 0 ? part.replace(special, '\\$&') : `(?<${part}>${component})`)).join('') + '$',
  );
  const parse = (url: string): Ids | undefined => {
    const match = pattern.exec(url);

    return match?.[0] === url ? match.groups : undefined;
  };

  return {
    parse,
    render(ids: Ids): string | null {
      const url = template.replace(marker, (_, name: keyof Ids) => ids[name] ?? '');
      const parsed = parse(url);

      return parsed && markers.every((id) => parsed[id as keyof Ids] === ids[id as keyof Ids]) ? url : null;
    },
  };
}

type Templates = { manga: string; chapter?: string };

function compileTemplates(templates: Templates) {
  return {
    manga: compileTemplate(templates.manga, 'mangaId'),
    chapter: templates.chapter === undefined ? undefined : compileTemplate(templates.chapter, 'chapterId'),
  };
}

/**
 * Builds an `offline` identity from URL templates. `accepted` holds optional templates per accepted upstream
 * source ID: `toLocal` uses them for works of that ID, an ID without its own templates uses the primary ones,
 * and `toUpstream` always uses the primary templates because exports carry the primary ID.
 */
export function urlTemplateIdentity(templates: Templates & { accepted?: Record<string, Templates> }): UpstreamIdentity {
  const primary = compileTemplates(templates);
  const { manga: mangaTemplate, chapter: chapterTemplate } = primary;
  const accepted = new Map<string, ReturnType<typeof compileTemplates>>();

  for (const [upstreamSourceId, entry] of Object.entries(templates.accepted ?? {})) {
    if (!/^(0|-?[1-9][0-9]{0,18})$/.test(upstreamSourceId)) {
      throw new SourceError('INVALID_ARGUMENT', 'Accepted URL templates must be keyed by upstream source ID');
    }

    accepted.set(upstreamSourceId, compileTemplates(entry));
  }

  return {
    async toLocal({ works, upstreamSourceId }, options) {
      options?.signal?.throwIfAborted();

      const { manga, chapter } = (upstreamSourceId === undefined ? undefined : accepted.get(upstreamSourceId)) ?? primary;

      return {
        works: works.map((work) => {
          const id = manga.parse(work.url)?.mangaId;

          return {
            key: work.key,
            manga: id ? { id } : null,
            chapters: work.chapters.map(({ url, number }): LocalChapterMatch => {
              if (id && !chapter && number) return { url, number };

              const match = id ? chapter?.parse(url) : undefined;

              return match?.chapterId && (match.mangaId === undefined || match.mangaId === id)
                ? { url, chapter: { id: match.chapterId } }
                : { url, unmatched: true };
            }),
          };
        }),
      };
    },
    async toUpstream({ works }, options) {
      options?.signal?.throwIfAborted();

      return {
        works: works.map(({ key, manga, chapters }) => {
          const mangaId = manga.id;
          const url = mangaTemplate.render({ mangaId });

          return {
            key,
            url,
            chapters: chapters.map(({ id, mangaId: parentId }) => ({
              id,
              url: url && parentId === mangaId ? (chapterTemplate?.render({ mangaId, chapterId: id }) ?? null) : null,
            })),
          };
        }),
      };
    },
  };
}
