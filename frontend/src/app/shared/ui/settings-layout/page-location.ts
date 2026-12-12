import { computed, effect, inject, type Signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, type ParamMap } from '@angular/router';

/** A labelled group of pages in the vertical menu of a settings screen. */
export interface PageGroup {
  readonly label: string;
  readonly pages: readonly string[];
}

/** The pages of one settings screen. */
export interface PageCatalog {
  readonly groups: readonly PageGroup[];
  readonly defaultPage: string;
  /** Sections each page lets a link open. */
  readonly fragments?: Readonly<Record<string, readonly string[]>>;
  /** Query parameters a page keeps beside `page`, such as a subpage or a notice. */
  readonly kept?: Readonly<Record<string, readonly string[]>>;
}

/** Where an address leads, and whether it must be rewritten to the current form. */
export interface PageLocation {
  readonly page: string;
  readonly fragment: string | undefined;
  readonly normalize: boolean;
  /** The kept query parameters of the page, when it has any. */
  readonly kept?: Readonly<Record<string, string>>;
}

/** An explicit valid `?page=` wins; otherwise the default page. */
export function resolvePageLocation(catalog: PageCatalog, params: ParamMap, fragment: string | null): PageLocation {
  const page = params.get('page');
  const explicit = catalog.groups.flatMap(({ pages }) => pages).find((candidate) => candidate === page);
  const selected = explicit ?? catalog.defaultPage;
  const section = catalog.fragments?.[selected]?.find((candidate) => candidate === fragment);
  const allowed = catalog.kept?.[selected] ?? [];
  const kept = Object.fromEntries(allowed.flatMap((name) => (params.has(name) ? [[name, params.get(name)!]] : [])));
  const stray = params.keys.some((name) => name !== 'page' && !allowed.includes(name));

  return {
    page: selected,
    fragment: section,
    normalize: stray || (page !== null && page !== explicit),
    ...(Object.keys(kept).length ? { kept } : {}),
  };
}

/**
 * The location of the current route in [catalog]. Invalid addresses are rewritten in place,
 * replacing the history entry so going back never lands on a redirect.
 */
export function pageLocation(catalog: PageCatalog): Signal<PageLocation> {
  const route = inject(ActivatedRoute);
  const router = inject(Router);
  const params = toSignal(route.queryParamMap, { requireSync: true });
  const fragment = toSignal(route.fragment, { requireSync: true });
  const location = computed(() => resolvePageLocation(catalog, params(), fragment()));

  effect(() => {
    const { normalize, page, fragment, kept } = location();

    if (normalize) {
      void router.navigate([], {
        relativeTo: route,
        queryParams: { page, ...kept },
        ...(fragment ? { fragment } : {}),
        replaceUrl: true,
      });
    }
  });

  return location;
}
