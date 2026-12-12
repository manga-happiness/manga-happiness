/** Dedicated route of an unsaved catalog manga; each identity segment is encoded independently. */
export const catalogMangaRoute = (source: string, id: string) => `/search/${encodeURIComponent(source)}/${encodeURIComponent(id)}`;
