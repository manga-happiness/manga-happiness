import '@angular/compiler';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import type { ReaderChapterRef } from '../../core/api/reader.models.js';
import { ReaderOptionsForm } from '../../shared/ui/reader-options-form/reader-options-form.js';
import { ChapterTransition, safeCommentsUrl, transitionState } from './chapter-transition/chapter-transition.js';
import type { TransitionKind } from './chapter-transition/chapter-transition.js';
import { screenOf } from './reader-layout.js';
import { navigationControls } from './reader-controls/reader-controls.js';
import { ReaderPage } from './reader-page/reader-page.js';
import { MAX_ZOOM, nextZoom } from './paged-viewer/paged-viewer.js';
import { VerificationNotice, verificationView } from './verification-notice/verification-notice.js';
import { ONLINE_AHEAD, verticalWindow } from './vertical-viewer/vertical-viewer.js';

const template = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const ref = (origin: ReaderChapterRef['origin'], reason: string | null = null): ReaderChapterRef => ({
  sourceId: 'toon',
  mangaId: '42',
  chapterId: '11',
  name: 'Chapter 11',
  number: '11',
  origin,
  unavailableReason: reason,
});

describe('vertical viewer', () => {
  it('requests only the images near the visible area of a 200-image chapter', () => {
    const visible = [120, 121];
    const near = Array.from({ length: 9 }, (_, index) => 118 + index);
    const downloaded = verticalWindow(visible, near, 200, false);
    const online = verticalWindow(visible, near, 200, true);

    expect(Math.min(...downloaded)).toBe(118);
    expect(Math.max(...downloaded)).toBe(126);
    expect(downloaded.length).toBeLessThan(12);
    expect(Math.max(...online)).toBe(121 + ONLINE_AHEAD);
    expect(online).toContain(119);
    expect(online).not.toContain(126);
    expect(verticalWindow([], [], 200, true)).toEqual([0, 1, 2, 3]);
    expect(verticalWindow([199], [198, 199], 200, true)).toEqual([199, 198]);
  });

  it('stacks images without gaps and reserves the space of known sizes', () => {
    const html = template('./vertical-viewer/vertical-viewer.html');
    const scss = template('./vertical-viewer/vertical-viewer.scss');

    expect(html).toContain('[style.aspect-ratio]="aspect(image.index)"');
    expect(scss).toMatch(/figure \{[^}]*margin: 0 auto;[^}]*padding: 0;/s);
    expect(scss).toMatch(/img \{[^}]*display: block;/s);
  });
});

describe('paged viewer', () => {
  it('zooms in steps over the fit, never below it nor beyond the maximum', () => {
    expect(nextZoom(1, 1)).toBe(1.25);
    expect(nextZoom(1, -1)).toBe(1);
    expect(nextZoom(MAX_ZOOM, 1)).toBe(MAX_ZOOM);
  });

  it('resets the zoom on every screen and fit change and zooms with a modifier on the wheel', () => {
    const source = template('./paged-viewer/paged-viewer.ts');
    const html = template('./paged-viewer/paged-viewer.html');

    expect(source).toMatch(/this\.screen\(\);\s*this\.fit\(\);\s*untracked\(\(\) => this\.reset\(\)\)/);
    expect(source).toContain('event.ctrlKey || event.metaKey');
    expect(html).toContain('(dblclick)="toggleZoom($event)"');
  });
});

describe('chapter transition', () => {
  it('tells whether the neighbour can be read, cannot, or does not exist', () => {
    expect(transitionState(ref('online'))).toBe('available');
    expect(transitionState(ref('downloaded'))).toBe('available');
    expect(transitionState(ref(null, 'SOURCE_UNAVAILABLE'))).toBe('unavailable');
    expect(transitionState(null)).toBe('none');
  });
});

describe('chapter comments', () => {
  it('accepts only absolute HTTP(S) addresses with a host and without credentials', () => {
    expect(safeCommentsUrl('https://mangaplus.shueisha.co.jp/comments/5011')).toBe('https://mangaplus.shueisha.co.jp/comments/5011');
    expect(safeCommentsUrl('http://example.test/c?id=1')).toBe('http://example.test/c?id=1');

    for (const value of [
      null,
      undefined,
      '',
      '/comments/5011',
      '//example.test/c',
      'https://',
      'https://user:secret@example.test/c',
      'javascript:alert(1)',
      'ftp://example.test/c',
      'https://example.test/a b',
    ]) {
      expect(safeCommentsUrl(value)).toBeNull();
    }
  });

  it('offers the link of the chapter just read only at the end', () => {
    const injector = Injector.create({ providers: [] });

    try {
      const component = runInInjectionContext(injector, () => new ChapterTransition());
      const kind = signal<TransitionKind>('next');
      const url = signal<string | null>('https://example.test/comments/11');
      const comments = () => (component as unknown as { comments: () => string | null }).comments();

      Object.defineProperty(component, 'kind', { value: kind });
      Object.defineProperty(component, 'commentsUrl', { value: url });
      expect(comments()).toBe('https://example.test/comments/11');
      kind.set('previous');
      expect(comments()).toBeNull();
      kind.set('next');
      url.set('https://user:pw@example.test/c');
      expect(comments()).toBeNull();
    } finally {
      injector.destroy();
    }
  });

  it('places the link after the other actions of every state and opens it in a new tab', () => {
    const html = template('./chapter-transition/chapter-transition.html');
    const groups = html.match(/<div class="mt-6[^"]*">[\s\S]*?<\/div>/g) ?? [];

    expect(groups).toHaveLength(3);

    for (const group of groups) {
      expect(group.trim().split('\n').at(-2)?.trim()).toBe('<ng-container [ngTemplateOutlet]="commentsLink" />');
    }

    expect(html).toMatch(/<a[^>]*\[href\]="url"[^>]*target="_blank"[^>]*rel="noopener noreferrer"/);
    expect(template('./reader-page/reader-page.html')).toContain('[commentsUrl]="current.commentsUrl"');
  });
});

describe('reader toolbar', () => {
  it('keeps the page controls beside the counter and the chapter controls at the ends', () => {
    const html = template('./reader-controls/reader-controls.html');
    const navigation = html.slice(
      html.indexOf('<div class="navigation">'),
      html.indexOf('</div>', html.indexOf('<div class="navigation">')),
    );
    const order = [...navigation.matchAll(/lucide(SkipBack|StepBack|StepForward|SkipForward)|class="position"/g)].map(
      (match) => match[1] ?? 'position',
    );

    expect(order).toEqual(['SkipBack', 'StepBack', 'position', 'StepForward', 'SkipForward']);
    expect(template('./reader-controls/reader-controls.scss')).toMatch(/\.navigation \{[^}]*flex-wrap: nowrap;/s);
  });

  it('mirrors the arrows in right-to-left paged reading: left goes forward, right goes back', () => {
    const available = { previousChapter: true, nextChapter: false, previousPage: false, nextPage: true };
    const order = (mirrored: boolean) => {
      const controls = navigationControls(mirrored, available);

      return [controls.outerLeft, controls.innerLeft, controls.innerRight, controls.outerRight].map((control) => [
        control.command,
        control.label,
        control.enabled,
      ]);
    };

    expect(order(false)).toEqual([
      ['previousChapter', 'reader.controls.previousChapter', true],
      ['previousPage', 'reader.controls.previousPage', false],
      ['nextPage', 'reader.controls.nextPage', true],
      ['nextChapter', 'reader.controls.nextChapter', false],
    ]);
    expect(order(true)).toEqual([
      ['nextChapter', 'reader.controls.nextChapter', false],
      ['nextPage', 'reader.controls.nextPage', true],
      ['previousPage', 'reader.controls.previousPage', false],
      ['previousChapter', 'reader.controls.previousChapter', true],
    ]);
    expect(template('./reader-controls/reader-controls.ts')).toContain("this.mode() === 'paged' && this.direction() === 'rtl'");
    expect(template('./reader-page/reader-page.html')).toContain('[direction]="options().direction"');
  });

  type Stepper = {
    command: (command: string) => void;
    position: ReturnType<typeof signal<number>>;
    transition: ReturnType<typeof signal<TransitionKind | null>>;
  };

  const page = (
    mode: 'paged' | 'vertical',
    screens: number[][],
    vertical?: { stepImage: (forward: boolean, current: number) => boolean },
  ) => {
    const position = signal(0);

    return Object.assign(Object.create(ReaderPage.prototype) as object, {
      chapter: () => null,
      options: () => ({ mode, direction: 'rtl', doublePage: true, doublePageStart: 2, fit: 'screen' }),
      position,
      transition: signal<TransitionKind | null>(null),
      screens: () => screens,
      current: () => screenOf(screens, position()),
      vertical: () => vertical,
    }) as unknown as Stepper;
  };

  it('turns paged screens, double pages included, and shows the end transition only after the last one', () => {
    const reader = page('paged', [[0], [1, 2], [3]]);

    reader.command('previousPage');
    expect([reader.position(), reader.transition()]).toEqual([0, null]);
    reader.command('nextPage');
    expect(reader.position()).toBe(1);
    reader.command('nextPage');
    expect(reader.position()).toBe(3);
    reader.command('nextPage');
    expect(reader.transition()).toBe('next');
    reader.command('previousPage');
    expect([reader.position(), reader.transition()]).toEqual([3, null]);
    reader.command('previousPage');
    expect(reader.position()).toBe(1);
  });

  it('steps through vertical images and ends with the transition from the real end only', () => {
    const steps: boolean[] = [];
    let remaining = 2;
    const reader = page('vertical', [[0], [1], [2]], {
      stepImage: (forward) => {
        steps.push(forward);

        return forward ? remaining-- > 0 : false;
      },
    });

    reader.command('nextPage');
    reader.command('nextPage');
    expect(reader.transition()).toBeNull();
    reader.command('nextPage');
    expect(reader.transition()).toBe('next');
    reader.command('previousPage');
    expect(reader.transition()).toBeNull();
    reader.command('previousPage');
    expect(reader.transition()).toBeNull();
    expect(steps).toEqual([true, true, true, false]);
  });
});

describe('verification notice', () => {
  it('says what each state means', () => {
    expect(verificationView('AUTO_SOLVING')).toBe('checking');
    expect(verificationView('WAITING_FOR_HUMAN')).toBe('waiting');
    expect(verificationView('WAITING_FOR_BROWSER')).toBe('waiting');
    expect(verificationView('RESOLVED')).toBe('resolved');
    expect(verificationView('EXPIRED')).toBe('ended');
    expect(verificationView('CANCELLED')).toBe('ended');
    expect(verificationView('BROWSER_LOST')).toBe('ended');
  });

  it('continues by itself when resolved and never retries by itself after expiry', () => {
    const resolved = vi.fn();
    const retried = vi.fn();
    // The state handling without the polling and clock owned by the constructor.
    const component = Object.assign(Object.create(VerificationNotice.prototype) as VerificationNotice, {
      currentState: signal(null),
      resolved: { emit: resolved },
      retry: { emit: retried },
    });

    component.update({ verificationId: 'v1', state: 'EXPIRED', expiresAt: 1 });
    expect(resolved).not.toHaveBeenCalled();
    expect(retried).not.toHaveBeenCalled();
    component.update({ verificationId: 'v1', state: 'RESOLVED', expiresAt: 1 });
    expect(resolved).toHaveBeenCalledOnce();
    expect(retried).not.toHaveBeenCalled();
  });

  it('states why an ended verification ended, the site blocking the server included', () => {
    const html = template('./verification-notice/verification-notice.html');

    expect(html).toMatch(
      /@default \{[\s\S]*@if \(current\(\)\?\.endReason; as reason\) \{\s*<p class="mt-2">\{\{ endText\(reason\) \| translate \}\}<\/p>/,
    );
    expect(html).toMatch(/@default \{[\s\S]*\(click\)="tryAgain\(\)"/);
  });

  it('links to the verification only for curators and administrators', () => {
    const html = template('./verification-notice/verification-notice.html');

    expect(html).toMatch(
      /@if \(canResolve\(\) && current\(\); as value\) \{\s*<a[^>]*\[routerLink\]="\['\/interventions', value\.verificationId\]"/,
    );
    expect(template('./reader-page/reader-page.html')).toContain('[canResolve]="curator()"');
  });
});

describe('reader options form', () => {
  it('reports valid changes at once and keeps an invalid start image out', () => {
    const injector = Injector.create({ providers: [] });

    try {
      const form = runInInjectionContext(injector, () => new ReaderOptionsForm()) as unknown as {
        changed: { subscribe: (next: (value: unknown) => void) => void };
        setStart: (value: string) => void;
        set: (patch: unknown) => void;
        startError: () => boolean;
        options: () => { doublePageStart: number };
      };
      const changes: unknown[] = [];

      Object.defineProperty(form, 'options', { value: () => ({ doublePageStart: 1 }) });
      form.changed.subscribe((value) => changes.push(value));
      form.set({ direction: 'ltr' });
      form.setStart('0');
      form.setStart('1.5');
      expect(form.startError()).toBe(true);
      form.setStart('2');
      expect(form.startError()).toBe(false);
      expect(changes).toEqual([{ direction: 'ltr' }, { doublePageStart: 2 }]);
    } finally {
      injector.destroy();
    }
  });
});

describe('reader controls and page', () => {
  it('gives every control a translated accessible name', () => {
    const html = template('./reader-controls/reader-controls.html');
    const buttons = html.match(/<button[\s\S]*?>/g) ?? [];

    expect(buttons.length).toBeGreaterThanOrEqual(9);

    for (const button of buttons) {
      expect(button).toMatch(/\[attr\.aria-label\]="[^"]*\| translate/);
    }
  });

  it('opens outside the shell chrome, leaves fullscreen before the reader and releases what it owns', () => {
    const page = template('./reader-page/reader-page.ts');
    const shell = template('../../shell/shell.html');

    expect(page).toMatch(/private escape\(\) \{\s*if \(this\.document\.fullscreenElement\) \{/);
    expect(page).toContain('providers: [ReaderSession, ReadingRecorder]');
    expect(page).toMatch(/onDestroy\(\(\) => \{\s*clearTimeout\(this\.hideTimer\);/);
    expect(shell).toContain('@if (!readerRoute()) {');
  });
});
