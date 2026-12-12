import { describe, expect, it } from 'vitest';
import { createDefaultContext, MemoryAcquisitionReferences } from '../../index.js';

describe('private acquisition references', () => {
  it('keeps tokens out of serialized references, isolates contexts and expires updates on the original deadline', () => {
    let now = 0;
    const references = new MemoryAcquisitionReferences({ now: () => now });
    const original = { token: 'private-token', cursor: 1 };
    const id = references.put(original, 1000);

    expect(id).not.toContain(original.token);
    original.cursor = 9;
    expect(references.get(id)).toEqual({ token: 'private-token', cursor: 1 });
    expect(createDefaultContext().references!.get(id)).toBeUndefined();
    now = 500;
    references.update(id, { token: 'private-token', cursor: 2 });
    now = 1000;
    expect(references.get(id)).toBeUndefined();
    expect(() => references.update(id, original)).toThrowError(expect.objectContaining({ code: 'OPERATION_RESULT_EXPIRED' }));
  });
  it('bounds private metadata and removes all entries on close/clear', () => {
    const references = new MemoryAcquisitionReferences({ now: () => 0 });
    const first = references.put({ token: 'first' });

    for (let i = 0; i < 128; i++) {
      references.put({ token: `private-${i}` });
    }

    expect(references.get(first)).toBeUndefined();
    expect(() => references.put('x'.repeat(300000))).toThrow();
    expect(() => references.put({}, 300001)).toThrow();
    const current = references.put({ token: 'current' });

    references.clear();
    expect(references.get(current)).toBeUndefined();
  });
});
