import { Pipe, inject } from '@angular/core';
import type { PipeTransform } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { Language } from '../../core/localization/language.js';

export type ByteUnit = 'B' | 'KB' | 'MB' | 'GB' | 'TB';

const units: ByteUnit[] = ['B', 'KB', 'MB', 'GB', 'TB'];
const formats = new Map<string, Intl.NumberFormat>();

/** Splits a byte count into a localized number and a binary unit (1 KB = 1024 B). */
export function byteSize(bytes: number, locale: string): { value: string; unit: ByteUnit } {
  let value = Number.isFinite(bytes) && bytes > 0 ? bytes : 0;
  let index = 0;

  while (value >= 1024 && index < units.length - 1) {
    value /= 1024;
    index++;
  }

  let format = formats.get(locale);

  if (!format) {
    formats.set(locale, (format = new Intl.NumberFormat(locale, { maximumFractionDigits: 1 })));
  }

  return { value: format.format(value), unit: units[index]! };
}

/** Byte count in the interface locale with a translated unit; impure so a language switch re-renders it. */
@Pipe({ name: 'uiBytes', pure: false })
export class UiBytes implements PipeTransform {
  private readonly language = inject(Language);
  private readonly translate = inject(TranslateService);

  transform(bytes: number | null | undefined): string {
    const { value, unit } = byteSize(bytes ?? 0, this.language.locale());

    return this.translate.instant('storage.size', {
      value,
      unit: this.translate.instant(`storage.units.${unit}`),
    });
  }
}
