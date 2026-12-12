import type { HttpRequest } from '../../domain/models/http/http-request.js';

export interface HttpTransport {
  request(request: HttpRequest): Promise<Response>;
}
