import { DOCUMENT } from '@angular/common';
import { DestroyRef, Injectable, InjectionToken, computed, inject, signal } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { TranslateService } from '@ngx-translate/core';
import { Optimus } from '@openng/optimus-ui/config';
import { firstValueFrom, timeout } from 'rxjs';
import { AuthSession } from '../auth/auth-session.js';
import english from '../../../i18n/en-us.json';
import portuguese from '../../../i18n/pt-br.json';

export type Locale = 'pt-br' | 'en-us';
export type LanguagePreference = 'auto' | Locale;
export const BROWSER_LANGUAGES = new InjectionToken<() => readonly string[]>('Browser languages', {
  providedIn: 'root',
  factory: () => () => browserLanguages(navigator),
});
export function browserLanguages(browser: { languages?: readonly string[]; language?: string }): readonly string[] {
  return browser.languages?.length ? browser.languages : browser.language ? [browser.language] : [];
}
export const LANGUAGE_TIMEOUT = new InjectionToken<number>('Language API timeout', {
  providedIn: 'root',
  factory: () => 5000,
});

export function resolveLanguage(preference: LanguagePreference, languages: readonly string[]): Locale {
  if (preference !== 'auto') {
    return preference;
  }

  for (const language of languages) {
    const base = language?.toLowerCase().replaceAll('_', '-').split('-')[0];

    if (base === 'pt') {
      return 'pt-br';
    }

    if (base === 'en') {
      return 'en-us';
    }
  }

  return 'en-us';
}

function readPreference(value: unknown): LanguagePreference {
  if (value && typeof value === 'object' && 'language' in value && ['auto', 'pt-br', 'en-us'].includes(String(value.language))) {
    return value.language as LanguagePreference;
  }

  throw new Error('Invalid language preference response');
}

@Injectable({ providedIn: 'root' })
export class Language {
  private readonly http = inject(HttpClient);
  private readonly translate = inject(TranslateService);
  private readonly document = inject(DOCUMENT);
  private readonly languages = inject(BROWSER_LANGUAGES);
  private readonly timeoutMs = inject(LANGUAGE_TIMEOUT);
  private readonly optimus = inject(Optimus, { optional: true });
  private readonly preferenceState = signal<LanguagePreference>('auto');
  private readonly effectiveState = signal<Locale>('en-us');
  private readonly loadingState = signal(false);
  private readonly loadErrorState = signal(false);
  /** Confirmed server preference; never written from browser detection. */
  readonly preference = this.preferenceState.asReadonly();
  readonly effective = this.effectiveState.asReadonly();
  readonly locale = computed(() => (this.effectiveState() === 'pt-br' ? 'pt-BR' : 'en-US'));
  readonly loading = this.loadingState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();
  private pending: Promise<void> | undefined;

  constructor() {
    this.translate.setTranslation('en-us', english);
    this.translate.setTranslation('pt-br', portuguese);
    this.translate.setFallbackLang('en-us');
    this.apply('auto');
    const changed = () => {
      if (this.preference() === 'auto') {
        this.apply('auto');
      }
    };

    this.document.defaultView?.addEventListener('languagechange', changed);
    // Signed out, only the browser decides; the signed-in user's preference is forgotten.
    const stop = inject(AuthSession, { optional: true })?.onSessionEnd(() => this.reset());

    inject(DestroyRef).onDestroy(() => {
      this.document.defaultView?.removeEventListener('languagechange', changed);
      stop?.();
    });
  }

  /**
   * Reads the signed-in user's preference; call only after authentication. Before sign-in the
   * language is resolved from the browser and nothing is read or written.
   */
  initialize(): Promise<void> {
    return (this.pending ??= this.load().finally(() => {
      this.pending = undefined;
    }));
  }

  private async load() {
    this.loadingState.set(true);

    try {
      const response = await firstValueFrom(this.http.get<unknown>('api/me/language').pipe(timeout(this.timeoutMs)));

      this.apply(readPreference(response));
      this.loadErrorState.set(false);
    } catch {
      this.loadErrorState.set(true);
    } finally {
      this.loadingState.set(false);
    }
  }

  /** The preference a "Preferências" page just saved; the interface follows it from now on. */
  confirm(value: string) {
    this.apply(readPreference({ language: value }));
    this.loadErrorState.set(false);
  }

  /** Back to the browser language, as on the screens before sign-in. */
  reset() {
    this.pending = undefined;
    this.loadErrorState.set(false);
    this.apply('auto');
  }

  /**
   * Optimus UI reads accessible names of its own controls (such as the paginator) from its
   * global translation, so it follows the effective language. Its placeholder is `{page}`.
   */
  private applyComponentLabels(locale: Locale) {
    if (!this.optimus) {
      return;
    }

    const catalog: Record<string, unknown> = locale === 'pt-br' ? portuguese : english;
    const label = (key: string) => String(catalog[`optimus.${key}`]).replaceAll('{{page}}', '{page}');

    this.optimus.setTranslation({
      aria: {
        ...this.optimus.translation.aria,
        pageLabel: label('pageLabel'),
        firstPageLabel: label('firstPageLabel'),
        prevPageLabel: label('prevPageLabel'),
        nextPageLabel: label('nextPageLabel'),
        lastPageLabel: label('lastPageLabel'),
        rowsPerPageLabel: label('rowsPerPageLabel'),
      },
    });
  }

  private apply(preference: LanguagePreference) {
    const effective = resolveLanguage(preference, preference === 'auto' ? this.languages() : []);

    this.preferenceState.set(preference);
    this.effectiveState.set(effective);
    this.translate.use(effective);
    this.applyComponentLabels(effective);
    this.document.documentElement.lang = effective === 'pt-br' ? 'pt-BR' : 'en-US';
  }
}
