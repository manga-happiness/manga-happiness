import type { OperationOptions, Source } from '@manga-happiness/extractor-sdk';
import { invokeSourceMethod } from '../application/services/source-invocation.js';
import { writeImage } from '../infrastructure/files/write-image.js';

/** Invokes a public source method; image methods are saved to `output`. */
export function invokeSource(
  source: Source,
  method: string,
  input: unknown,
  options: OperationOptions = {},
  output?: string,
): Promise<unknown> {
  return invokeSourceMethod(source, method, input, options, output === undefined ? undefined : (image) => writeImage(image, output));
}
