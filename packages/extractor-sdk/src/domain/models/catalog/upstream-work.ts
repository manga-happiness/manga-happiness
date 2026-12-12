import type { UpstreamChapter } from './upstream-chapter.js';

export interface UpstreamWork {
  key: string;
  url: string;
  title?: string;
  chapters: UpstreamChapter[];
}
