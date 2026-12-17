export interface LibraryPageResult<T> {
  items: T[];
  hasMore: boolean;
  libraryEmpty: boolean;
  total: number;
}
