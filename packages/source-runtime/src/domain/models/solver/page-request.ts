/** A request a solver can make exactly as the source did: a `GET`, or a `POST` of a form. */
export type PageRequest = { url: string; method: 'GET' } | { url: string; method: 'POST'; form: string };
