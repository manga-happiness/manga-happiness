export interface PersonalLibraryWork {
  libraryId: string;
  librarySourceId: string;
  title: string;
  coverUrl: string | null;
  serverCategoryIds: string[];
  personalCategoryIds: string[];
}

export interface PersonalLibraryMembership {
  included: boolean;
  categoryIds: string[];
}

export interface EligibleLibraryWork {
  libraryId: string;
  sourceId: string;
  title: string;
  coverUrl: string | null;
}

export interface EligibleLibraryPage {
  items: EligibleLibraryWork[];
  hasMore: boolean;
  serverEmpty: boolean;
  total: number;
}

export interface PersonalLibraryPreferences {
  autoAdd: boolean;
}
export type PersonalLibrarySort = 'latest-release' | 'title-asc' | 'title-desc';
