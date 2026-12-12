export interface SourceBundleOptions {
  /** Absolute path of the source's entry module (TypeScript or JavaScript). */
  entry: string;
  /** Directory that bundle paths are relative to; defaults to the entry's directory. */
  workingDirectory?: string;
  /** Comment placed at the start of the bundle, such as the source's license summary. */
  banner?: string;
}
