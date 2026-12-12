export class InvalidReferenceError extends Error {
  readonly code = 'INVALID_REFERENCE';

  constructor(message: string) {
    super(message);
    this.name = 'InvalidReferenceError';
  }
}
