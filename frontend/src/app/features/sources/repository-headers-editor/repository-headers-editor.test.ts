import '@angular/compiler';
import { Injector, runInInjectionContext } from '@angular/core';
import { expect, it } from 'vitest';
import { RepositoryHeadersEditor } from './repository-headers-editor.js';

it('preserves consecutive name and value edits before the parent renders again', () => {
  const injector = Injector.create({ providers: [] });

  try {
    const editor = runInInjectionContext(injector, () => new RepositoryHeadersEditor());

    editor.headers.set([]);
    editor.add();
    editor.patch(0, 'name', 'Authorization');
    editor.patch(0, 'value', 'Bearer controlled-draft');
    expect(editor.headers()).toEqual([{ name: 'Authorization', value: 'Bearer controlled-draft' }]);
    editor.add();
    editor.patch(1, 'name', 'X-Api-Key');
    editor.patch(1, 'value', 'controlled-key');
    expect(editor.headers()[0]!.name).toBe('Authorization');
    expect(editor.headers()[1]).toEqual({ name: 'X-Api-Key', value: 'controlled-key' });
    editor.remove(0);
    expect(editor.headers()).toEqual([{ name: 'X-Api-Key', value: 'controlled-key' }]);
  } finally {
    injector.destroy();
  }
});
