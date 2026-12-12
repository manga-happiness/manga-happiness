import type { ResolvedImage } from '../models/resolved-image.js';
import type { Page } from '../../domain/models/catalog/page.js';
import type { OperationOptions } from '../../domain/models/source/operation-options.js';

export type ImageResolver = (page: Page, options: OperationOptions) => Promise<ResolvedImage>;
