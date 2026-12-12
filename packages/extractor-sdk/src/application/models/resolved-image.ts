export interface ResolvedImage {
  url: string;
  headers?: Record<string, string>;
  redirect?: 'follow' | 'error';
}
