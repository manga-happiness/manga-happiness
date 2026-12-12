import type { ReceivedSourceOffer } from '@manga-happiness/extractor-sdk';

interface CommandBase {
  operationId: string;
  sourceId: string;
  expectedRevision: string | null;
}

export type PackageCommand = CommandBase &
  (
    | { step: 'PREPARE'; offer: ReceivedSourceOffer; artifactId: string; targetRevision?: string; reinstall?: boolean }
    | { step: 'ACTIVATE'; hash: string; targetRevision: string }
    | { step: 'REMOVE' }
    | { step: 'DISCARD'; hash: string }
  );
