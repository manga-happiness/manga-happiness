import { inspectChallenge } from '@manga-happiness/extractor-sdk';
import type { HttpRequest, HttpTransport } from '@manga-happiness/extractor-sdk';

export class ChallengeAwareTransport implements HttpTransport {
  constructor(private delegate: HttpTransport) {}

  async request(request: HttpRequest): Promise<Response> {
    return inspectChallenge(await this.delegate.request(request), request.url);
  }
}
