export interface UpstreamWorkMatch {
  key: string;
  url: string | null;
  chapters: { id: string; url: string | null }[];
}
