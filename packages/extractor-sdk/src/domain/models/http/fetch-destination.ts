/**
 * What a request is for, as a browser makes it: `document` opens a page, `empty` is a fetch or XHR and `image` loads
 * an image. The names are those of the Fetch standard's `request.destination`.
 */
export type FetchDestination = 'document' | 'empty' | 'image';
