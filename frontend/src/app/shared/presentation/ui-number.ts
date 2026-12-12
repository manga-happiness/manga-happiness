import { Pipe, inject } from '@angular/core';
import type { PipeTransform } from '@angular/core';
import { Language } from '../../core/localization/language.js';

const formats = new Map<string, Intl.NumberFormat>();

/** Number in the effective interface locale; impure so a language switch re-renders it. */
@Pipe({ name: 'uiNumber', pure: false })
export class UiNumber implements PipeTransform {
  private readonly language = inject(Language);

  transform(value: number | null): string {
    const locale = this.language.locale();
    let format = formats.get(locale);

    if (!format) {
      formats.set(locale, (format = new Intl.NumberFormat(locale)));
    }

    return format.format(value ?? 0);
  }
}
