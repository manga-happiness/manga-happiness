import { Pipe, inject } from '@angular/core';
import type { PipeTransform } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import type { Choice, Definition } from '../../core/api/catalog.models.js';

/**
 * Interface translations for preference/filter metadata of the initial sources. Anything not
 * listed keeps the editorial text received from the source. Do not add catalogs for new sources.
 */
export const sourceMetadata: Record<string, Record<string, { label: string; description?: string; choices?: Record<string, string> }>> = {
  'pt.toonlivre': {
    sortBy: {
      label: 'metadata.order',
      choices: {
        popular: 'metadata.popular',
        release: 'metadata.release',
        updated: 'metadata.updated',
        rating: 'metadata.rating',
        title: 'metadata.title',
      },
    },
    sortOrder: {
      label: 'metadata.direction',
      choices: { desc: 'metadata.desc', asc: 'metadata.asc' },
    },
    alternativeTitlePref: {
      label: 'metadata.alternative',
      description: 'metadata.alternativeDescription',
    },
  },
  'pt.mangaflix': {
    genre: { label: 'metadata.genres', choices: { '': 'metadata.all' } },
  },
};

@Pipe({ name: 'sourceText', pure: false })
export class SourceText implements PipeTransform {
  private readonly translate = inject(TranslateService);

  transform(definition: Definition, source: string, field: 'label' | 'description' | 'choice' = 'label', choice?: Choice): string {
    const metadata = sourceMetadata[source]?.[definition.id];
    const key = field === 'choice' ? metadata?.choices?.[choice?.value ?? ''] : metadata?.[field];

    return key ? this.translate.instant(key) : ((field === 'choice' ? choice?.label : definition[field]) ?? '');
  }
}
