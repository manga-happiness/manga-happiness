import '@angular/compiler';
import { expect, it } from 'vitest';
import english from '../../../i18n/en-us.json';
import portuguese from '../../../i18n/pt-br.json';
import { checkFailure } from './check-reasons.js';

/** The text of a key in a catalog that mixes flat keys and nested objects, with its parameters filled in. */
function text(catalog: Record<string, unknown>, key: string, params: Readonly<Record<string, string | number>> = {}): string {
  const value =
    catalog[key] ?? key.split('.').reduce<unknown>((node, part) => (node as Record<string, unknown> | undefined)?.[part], catalog);

  expect(value, key).toBeTypeOf('string');

  return (value as string).replace(/{{(\w+)}}/g, (_, name: string) => String(params[name]));
}

const portugueseTitle = (code: string, status: number | null) => {
  const failure = checkFailure(code, status);

  text(english, failure.title, failure.params);

  if (failure.explanation) {
    text(english, failure.explanation);
  }

  return text(portuguese, failure.title, failure.params);
};
const explanation = (status: number) => checkFailure('HTTP_ERROR', status).explanation;

it('names the status of an HTTP failure and explains it', () => {
  expect(portugueseTitle('HTTP_ERROR', 404)).toBe('Erro HTTP 404 (Not Found)');
  expect(text(portuguese, explanation(404)!)).toContain('A página da obra não existe mais no site');
  expect(portugueseTitle('HTTP_ERROR', 503)).toBe('Erro HTTP 503 (Service Unavailable)');
  expect(text(portuguese, explanation(503)!)).toContain('fora do ar ou sobrecarregado');
  expect(text(english, checkFailure('HTTP_ERROR', 404).title, checkFailure('HTTP_ERROR', 404).params)).toContain('404 (Not Found)');
});

it('explains a status without a text of its own by its range', () => {
  expect(portugueseTitle('HTTP_ERROR', 418)).toBe("Erro HTTP 418 (I'm a teapot)");
  expect(explanation(418)).toBe('updateErrors.http.explanation.client');
  expect(portugueseTitle('HTTP_ERROR', 599)).toBe('Erro HTTP 599');
  expect(explanation(599)).toBe('updateErrors.http.explanation.server');
  expect(portugueseTitle('HTTP_ERROR', 522)).toBe('Erro HTTP 522 (Connection Timed Out)');
  expect(explanation(522)).toBe('updateErrors.http.explanation.cloudflare');
  expect(explanation(302)).toBe('updateErrors.http.explanation.other');
});

it('invents no status when none is known', () => {
  expect(portugueseTitle('HTTP_ERROR', null)).toBe('Falha na comunicação com o site');
  expect(text(portuguese, checkFailure('HTTP_ERROR', null).explanation!)).toContain('sem um status HTTP');
});

it.each(['EXPIRED', 'NO_LONGER_NEEDED', 'CANCELLED', 'BROWSER_LOST', 'BROWSER_FAILED', 'SERVER_BLOCKED', 'RUNNER_STOPPED'])(
  'explains a verification that ended as %s',
  (end) => {
    const failure = checkFailure(`VERIFICATION_${end}`, null);

    expect(portugueseTitle(`VERIFICATION_${end}`, null)).not.toBe('');
    expect(failure).toMatchObject({ verification: true, explanation: `interventions.ended.${end}` });
  },
);

it('explains a site that makes its visitors wait as a failure no person can solve', () => {
  expect(checkFailure('SOURCE_LIMITED', null)).toEqual({
    title: 'checks.reason.SOURCE_LIMITED',
    params: {},
    explanation: 'errors.SOURCE_LIMITED',
    verification: false,
  });
  expect(portugueseTitle('SOURCE_LIMITED', null)).toBe('O site pediu para esperar');
});

it('reads unknown codes as a general failure', () => {
  expect(checkFailure('VERIFICATION_LATER_REASON', null)).toMatchObject({ title: 'updateErrors.verification.other', explanation: null });
  expect(checkFailure('SOMETHING_NEW', null)).toMatchObject({ title: 'checks.reason.OTHER', verification: false });
  expect(checkFailure('CHALLENGE', null).title).toBe('checks.reason.INTERVENTION_REQUIRED');
  expect(portugueseTitle('NO_CHAPTERS', null)).toBe('A fonte não listou capítulos');
});
