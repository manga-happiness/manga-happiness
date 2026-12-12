import { SourceError } from './source-error.js';

export class UnsupportedCapabilityError extends SourceError {
  constructor(capability: string) {
    super('UNSUPPORTED_CAPABILITY', `Source does not support ${capability}`, { capability });
  }
}
