import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

it('explains a failed work with the reason of the update errors page, status of an HTTP failure included', () => {
  const works = read('./check-run-works.html');
  const failed = works.slice(works.indexOf("@case ('FAILED')"), works.indexOf("@case ('SKIPPED')"));

  expect(failed).toContain("@let reason = failure(item.reason ?? '', item.httpStatus);");
  expect(failed).toContain('(reason.title | translate: reason.params)');
  expect(failed).toContain('{{ explanation | translate }}');
});

it('names a run of works that failed before as a new attempt in the summary', () => {
  const settings = read('../check-settings/check-settings.html');

  expect(settings).toContain("'checks.origin.' + (run.scope === 'RETRY' ? run.scope : run.origin) | translate");
});
