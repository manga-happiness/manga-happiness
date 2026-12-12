/** Shared in-memory session primitive; persistent runtime adapters extend this authority. */
export interface SessionCookieInput {
  url: string;
  cookie: string;
}
