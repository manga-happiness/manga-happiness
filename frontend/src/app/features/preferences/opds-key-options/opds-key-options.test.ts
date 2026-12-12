import '@angular/compiler';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { TranslateService } from '@ngx-translate/core';
import { expect, it } from 'vitest';
import { DEFAULT_OPDS_OPTIONS } from '../../../core/api/reading-api-keys.models.js';
import type { OpdsAutomationChoice, OpdsKeyOptions, ReadingApiKey } from '../../../core/api/reading-api-keys.models.js';
import { Language } from '../../../core/localization/language.js';
import { OpdsKeyOptionsEditor } from './opds-key-options.js';

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

interface Editor {
  key: unknown;
  choices: unknown;
  automationOptions(): { value: string; label: string }[];
  mediaTypes(): { value: string; label: string }[];
  chosen(): string[];
  showAutomations(): boolean;
  set<K extends keyof OpdsKeyOptions>(name: K, value: OpdsKeyOptions[K]): void;
  selectAutomations(value: readonly string[] | null): void;
  changed: { subscribe(listener: (value: OpdsKeyOptions) => void): unknown };
}

const readahead: OpdsAutomationChoice = { id: 'readahead', kind: 'readahead' };
const removal: OpdsAutomationChoice = { id: 'removal', kind: 'removal' };
const anilist: OpdsAutomationChoice = { id: 'tracker:c1', kind: 'tracker', provider: 'AniList', accountName: 'ana' };

function editor(options: Partial<OpdsKeyOptions>, choices: OpdsAutomationChoice[]) {
  const injector = Injector.create({
    providers: [
      { provide: Language, useValue: { effective: signal('en-us') } },
      {
        provide: TranslateService,
        useValue: {
          instant: (key: string, params?: Record<string, string>) => (params ? `t:${key}:${JSON.stringify(params)}` : `t:${key}`),
        },
      },
    ],
  });
  const component = runInInjectionContext(injector, () => new OpdsKeyOptionsEditor()) as unknown as Editor;
  const key: ReadingApiKey = { id: 'k1', name: 'Tablet', createdAt: 1, scopes: ['opds'], opds: { ...DEFAULT_OPDS_OPTIONS, ...options } };

  for (const [name, value] of Object.entries({ key, choices })) {
    const node = (component[name as keyof Editor] as unknown as Record<symbol, InputNode>)[SIGNAL]!;

    node.applyValueToInputSignal(node, value);
  }

  const emitted: OpdsKeyOptions[] = [];

  component.changed.subscribe((value) => emitted.push(value));

  return { component, emitted };
}

it('offers the three CBZ types and names tracker items by service and account', () => {
  const { component } = editor({}, [readahead, removal, anilist]);

  expect(component.mediaTypes().map(({ value }) => value)).toEqual(['modern', 'legacy', 'compatible']);
  expect(component.automationOptions()).toEqual([
    { value: 'readahead', label: 't:apiKeys.opds.automation.readahead' },
    { value: 'removal', label: 't:apiKeys.opds.automation.removal' },
    { value: 'tracker:c1', label: 't:apiKeys.opds.automation.tracker:{"provider":"AniList","account":"ana"}' },
  ]);
  expect(component.showAutomations()).toBe(true);
});

it('hides the automations when nothing is offered or when OPDS reading records nothing', () => {
  expect(editor({}, []).component.showAutomations()).toBe(false);
  expect(editor({ recordProgress: false, markReadOnDownload: false }, [removal]).component.showAutomations()).toBe(false);
  expect(editor({ recordProgress: false, markReadOnDownload: true }, [removal]).component.showAutomations()).toBe(true);
});

it('shows only the offered items it holds and emits whole options on each change', () => {
  // Readahead stays stored for a curator demoted to reader, but the reader is not offered it.
  const { component, emitted } = editor({ automations: ['readahead', 'removal'] }, [removal]);

  expect(component.chosen()).toEqual(['removal']);
  component.selectAutomations([]);
  component.set('cbzMediaType', 'legacy');
  expect(emitted).toEqual([
    { ...DEFAULT_OPDS_OPTIONS, automations: [] },
    { ...DEFAULT_OPDS_OPTIONS, automations: ['readahead', 'removal'], cbzMediaType: 'legacy' },
  ]);
});
