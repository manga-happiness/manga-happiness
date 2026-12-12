/** A category of library works; its name is displayed as typed. */
export interface Category {
  id: string;
  name: string;
}

/** A set of category IDs, as the server sends and receives default categories and assignments. */
export interface CategoryIds {
  categoryIds: string[];
}

/** Stands for works without any category in a category rule. */
export const UNCATEGORIZED = 'UNCATEGORIZED';

/** Include and exclude lists of one use of categories; an empty include list admits every work. */
export interface CategoryRule {
  include: string[];
  exclude: string[];
}

export const MAX_CATEGORY_NAME = 64;

/** Mirrors the server rule: a trimmed name of 1 to 64 characters. */
export function validCategoryName(name: string): boolean {
  const trimmed = name.trim();

  return trimmed.length > 0 && trimmed.length <= MAX_CATEGORY_NAME;
}

/** Whether a work with [categories] is inside [rule], as the server decides. */
export function ruleAdmits(rule: CategoryRule, categories: readonly string[]): boolean {
  const uncategorized = categories.length === 0;

  if (uncategorized && rule.exclude.includes(UNCATEGORIZED)) {
    return false;
  }

  if (categories.some((id) => rule.exclude.includes(id))) {
    return false;
  }

  if (rule.include.length === 0) {
    return true;
  }

  return (uncategorized && rule.include.includes(UNCATEGORIZED)) || categories.some((id) => rule.include.includes(id));
}
