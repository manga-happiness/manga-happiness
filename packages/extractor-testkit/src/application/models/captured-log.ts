/** One record a source wrote through `SourceContext.log`, as captured in a test. */
export interface CapturedLog {
  level: 'trace' | 'debug' | 'info' | 'warn' | 'error';
  message: string;
  tags: Readonly<Record<string, string>>;
}
