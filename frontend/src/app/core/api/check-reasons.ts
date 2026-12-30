import { errorCodeMessage } from './api-errors.js';

const KNOWN_REASONS = new Set([
  'INTERVENTION_REQUIRED',
  'SERVER_BLOCKED',
  'SOURCE_LIMITED',
  'NO_CHAPTERS',
  'TIMEOUT',
  'SOURCE_UNAVAILABLE',
  'SOURCE_NOT_INSTALLED',
  'RUNTIME_UNAVAILABLE',
  'LIBRARY_NOT_FOUND',
  'LIBRARY_SOURCE_UNKNOWN',
]);

/** Translation key of the typed reason of a skipped or failed work; unknown codes read as a generic failure. */
export function checkReasonKey(code: string): string {
  // A challenge that opened no verification.
  if (code === 'CHALLENGE') {
    return 'checks.reason.INTERVENTION_REQUIRED';
  }

  if (KNOWN_REASONS.has(code)) {
    return `checks.reason.${code}`;
  }

  const message = errorCodeMessage(code);

  return message === 'errors.generic' ? 'checks.reason.OTHER' : message;
}

/** Why a work failed its chapter check, as translation keys: a short title and, when there is one, what it means. */
export interface CheckFailure {
  readonly title: string;
  readonly params: Readonly<Record<string, string | number>>;
  readonly explanation: string | null;
  /** Whether a verification that nobody solved caused it. */
  readonly verification: boolean;
}

/** Standard names of HTTP statuses, which are technical identifiers and never translated. */
const STATUS_NAMES: Readonly<Record<number, string>> = {
  300: 'Multiple Choices',
  301: 'Moved Permanently',
  302: 'Found',
  303: 'See Other',
  304: 'Not Modified',
  307: 'Temporary Redirect',
  308: 'Permanent Redirect',
  400: 'Bad Request',
  401: 'Unauthorized',
  402: 'Payment Required',
  403: 'Forbidden',
  404: 'Not Found',
  405: 'Method Not Allowed',
  406: 'Not Acceptable',
  407: 'Proxy Authentication Required',
  408: 'Request Timeout',
  409: 'Conflict',
  410: 'Gone',
  411: 'Length Required',
  412: 'Precondition Failed',
  413: 'Content Too Large',
  414: 'URI Too Long',
  415: 'Unsupported Media Type',
  416: 'Range Not Satisfiable',
  417: 'Expectation Failed',
  418: "I'm a teapot",
  421: 'Misdirected Request',
  422: 'Unprocessable Content',
  423: 'Locked',
  424: 'Failed Dependency',
  425: 'Too Early',
  426: 'Upgrade Required',
  428: 'Precondition Required',
  429: 'Too Many Requests',
  431: 'Request Header Fields Too Large',
  451: 'Unavailable For Legal Reasons',
  500: 'Internal Server Error',
  501: 'Not Implemented',
  502: 'Bad Gateway',
  503: 'Service Unavailable',
  504: 'Gateway Timeout',
  505: 'HTTP Version Not Supported',
  506: 'Variant Also Negotiates',
  507: 'Insufficient Storage',
  508: 'Loop Detected',
  511: 'Network Authentication Required',
  // Cloudflare's own, for a site it cannot reach.
  520: 'Web Server Returned an Unknown Error',
  521: 'Web Server Is Down',
  522: 'Connection Timed Out',
  523: 'Origin Is Unreachable',
  524: 'A Timeout Occurred',
  525: 'SSL Handshake Failed',
  526: 'Invalid SSL Certificate',
};

/** Statuses with an explanation of their own; the others take the one of their range. */
const EXPLAINED_STATUSES = new Set([401, 403, 404, 410, 429, 500, 502, 503, 504]);

/** Verification ends with a title and an explanation of their own. */
const VERIFICATION_ENDS = new Set([
  'EXPIRED',
  'NO_LONGER_NEEDED',
  'CANCELLED',
  'BROWSER_LOST',
  'BROWSER_FAILED',
  'SERVER_BLOCKED',
  'RUNNER_STOPPED',
]);

const VERIFICATION = 'VERIFICATION_';

function statusExplanation(status: number): string {
  if (EXPLAINED_STATUSES.has(status)) {
    return `updateErrors.http.explanation.${status}`;
  }

  if (status >= 520 && status <= 526) {
    return 'updateErrors.http.explanation.cloudflare';
  }

  if (status >= 400 && status < 500) {
    return 'updateErrors.http.explanation.client';
  }

  return status >= 500 ? 'updateErrors.http.explanation.server' : 'updateErrors.http.explanation.other';
}

/** Explains the public code of a failed chapter check, with the status of an HTTP failure when it is known. */
export function checkFailure(code: string, httpStatus: number | null): CheckFailure {
  if (code === 'HTTP_ERROR') {
    if (httpStatus === null) {
      return {
        title: 'updateErrors.http.noStatus',
        params: {},
        explanation: 'updateErrors.http.explanation.none',
        verification: false,
      };
    }

    const name = STATUS_NAMES[httpStatus];

    return {
      title: name ? 'updateErrors.http.title' : 'updateErrors.http.titleUnnamed',
      params: name ? { status: httpStatus, name } : { status: httpStatus },
      explanation: statusExplanation(httpStatus),
      verification: false,
    };
  }

  if (code.startsWith(VERIFICATION)) {
    const end = code.slice(VERIFICATION.length);
    const known = VERIFICATION_ENDS.has(end);

    return {
      title: `updateErrors.verification.${known ? end : 'other'}`,
      params: {},
      explanation: known ? `interventions.ended.${end}` : null,
      verification: true,
    };
  }

  return {
    title: checkReasonKey(code),
    params: {},
    explanation: code === 'SOURCE_LIMITED' ? 'errors.SOURCE_LIMITED' : null,
    verification: false,
  };
}
