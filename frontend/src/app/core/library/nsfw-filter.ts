/**
 * The items an NSFW switch leaves visible: with [hide] on, those whose effective classification is
 * NSFW leave the list, except the ones [keep] names (a choice already made stays visible).
 */
export function withoutNsfw<T>(
  items: readonly T[],
  hide: boolean,
  nsfw: (item: T) => boolean,
  keep: (item: T) => boolean = () => false,
): T[] {
  return hide ? items.filter((item) => !nsfw(item) || keep(item)) : [...items];
}
