import { describe, expect, it } from 'vitest';
import { keyAction, swipeAction, zoneAction, zoneAt } from './reader-input.js';

describe('reader input', () => {
  it('divides the reader in thirds', () => {
    expect(zoneAt(10, 900)).toBe('left');
    expect(zoneAt(450, 900)).toBe('center');
    expect(zoneAt(890, 900)).toBe('right');
    expect(zoneAt(5, 0)).toBe('center');
  });

  it('turns screens by side, mirrored in Japanese direction, and toggles controls in the center', () => {
    expect(zoneAction('right', 'paged', 'ltr')).toBe('next');
    expect(zoneAction('left', 'paged', 'ltr')).toBe('previous');
    expect(zoneAction('left', 'paged', 'rtl')).toBe('next');
    expect(zoneAction('right', 'paged', 'rtl')).toBe('previous');
    expect(zoneAction('center', 'paged', 'rtl')).toBe('toggle');
    expect(zoneAction('right', 'vertical', 'rtl')).toBe('next');
    expect(zoneAction('left', 'vertical', 'rtl')).toBe('previous');
  });

  it('maps keys the same way', () => {
    expect(keyAction('ArrowRight', 'paged', 'ltr')).toBe('next');
    expect(keyAction('ArrowRight', 'paged', 'rtl')).toBe('previous');
    expect(keyAction('ArrowLeft', 'paged', 'rtl')).toBe('next');
    expect(keyAction(' ', 'paged', 'rtl')).toBe('next');
    expect(keyAction(' ', 'paged', 'rtl', true)).toBe('previous');
    expect(keyAction('PageDown', 'vertical', 'ltr')).toBe('next');
    expect(keyAction('ArrowDown', 'vertical', 'ltr')).toBeNull();
    expect(keyAction('+', 'paged', 'ltr')).toBe('zoomIn');
    expect(keyAction('-', 'paged', 'ltr')).toBe('zoomOut');
    expect(keyAction('0', 'paged', 'ltr')).toBe('zoomReset');
    expect(keyAction('Escape', 'paged', 'ltr')).toBe('exit');
    expect(keyAction('a', 'paged', 'ltr')).toBeNull();
  });

  it('turns screens by horizontal swipe, mirrored in Japanese direction', () => {
    expect(swipeAction(120, 10, 'paged', 'rtl')).toBe('next');
    expect(swipeAction(120, 10, 'paged', 'ltr')).toBe('previous');
    expect(swipeAction(-120, 10, 'paged', 'ltr')).toBe('next');
    expect(swipeAction(20, 0, 'paged', 'ltr')).toBeNull();
    expect(swipeAction(100, 90, 'paged', 'ltr')).toBeNull();
    expect(swipeAction(120, 0, 'vertical', 'ltr')).toBeNull();
  });
});
