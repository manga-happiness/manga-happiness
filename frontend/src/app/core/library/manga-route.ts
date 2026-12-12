import type { Params } from '@angular/router';
import type { Manga } from '../api/catalog.models.js';

/** Internal dedicated manga route; each identity segment is encoded independently. */
export const mangaRoute = (source: string, id: string) => `/manga/${encodeURIComponent(source)}/${encodeURIComponent(id)}`;

/** Canonical route of a saved entry (`/manga/{sourceIdOrUnknown}/{libraryId}`). */
export const savedMangaRoute = (manga: Manga) => mangaRoute(manga.librarySourceId ?? manga.sourceId, manga.libraryId ?? manga.id);

/**
 * Query parameter naming the library a work page was opened from. It is absent for "Minha biblioteca"
 * and `server-library` for "Biblioteca do servidor"; the work page and the reader carry it so the
 * return and the selected navigation follow the origin.
 */
export const MANGA_ORIGIN_PARAM = 'from';
export const SERVER_LIBRARY_ORIGIN = 'server-library';

/** Whether the given query parameter value names the server library. */
export const fromServerLibrary = (value: string | null | undefined) => value === SERVER_LIBRARY_ORIGIN;

/** Query parameters that keep the origin; empty for "Minha biblioteca". */
export const mangaOriginParams = (serverLibrary: boolean): Params => (serverLibrary ? { [MANGA_ORIGIN_PARAM]: SERVER_LIBRARY_ORIGIN } : {});

/** Library list a work page returns to for its origin. */
export const originLibraryRoute = (serverLibrary: boolean) => (serverLibrary ? '/server-library' : '/my-library');
