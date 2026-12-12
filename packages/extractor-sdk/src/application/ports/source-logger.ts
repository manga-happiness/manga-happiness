/**
 * Optional log capability of a source context. Messages and tags must never carry headers,
 * cookies, tokens or signed URLs. The host adds the runtime context (source, operation) itself;
 * a source sets only its free `key=value` tags, which the host bounds in number and format, and
 * hosts may drop records below `info`.
 */
export interface SourceLogger {
  trace(message: string, tags?: Readonly<Record<string, string>>): void;
  debug(message: string, tags?: Readonly<Record<string, string>>): void;
  info(message: string, tags?: Readonly<Record<string, string>>): void;
  warn(message: string, tags?: Readonly<Record<string, string>>): void;
  error(message: string, tags?: Readonly<Record<string, string>>): void;
}
