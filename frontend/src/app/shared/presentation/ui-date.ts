import { Pipe, inject } from '@angular/core';
import type { PipeTransform } from '@angular/core';
import { Language } from '../../core/localization/language.js';

const formats = new Map<string, Intl.DateTimeFormat>();

/** Formats UTC calendar dates, local date-times and local times of day in the effective interface locale. */
@Pipe({ name: 'uiDate', pure: false })
export class UiDate implements PipeTransform {
  private readonly language = inject(Language);

  transform(value: string | number | null, mode: 'date' | 'dateTime' | 'time' = 'date'): string {
    if (value === null || value === '') {
      return '';
    }

    const date = new Date(value);

    if (Number.isNaN(date.valueOf())) {
      return String(value);
    }

    const locale = this.language.locale();
    const key = `${locale}:${mode}`;
    let format = formats.get(key);

    if (!format) {
      format = new Intl.DateTimeFormat(
        locale,
        mode === 'dateTime'
          ? {
              year: 'numeric',
              month: '2-digit',
              day: '2-digit',
              hour: '2-digit',
              minute: '2-digit',
            }
          : mode === 'time'
            ? { hour: '2-digit', minute: '2-digit' }
            : { timeZone: 'UTC' },
      );
      formats.set(key, format);
    }

    return format.format(date);
  }
}
