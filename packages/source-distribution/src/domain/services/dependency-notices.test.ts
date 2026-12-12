import { describe, expect, it } from 'vitest';
import { dependencyNotices } from './dependency-notices.js';

describe('bundled dependency notices', () => {
  it('lists every dependency with its license texts in a stable order', () => {
    const zeta = { name: 'zeta', version: '2.0.0', license: 'ISC', licenseFiles: [] };
    const alpha = {
      name: '@scope/alpha',
      version: '1.0.0',
      license: 'MIT',
      licenseFiles: [
        { name: 'NOTICE', text: 'Alpha notice\r\n' },
        { name: 'LICENSE', text: 'MIT License text' },
      ],
    };
    const text = dependencyNotices([zeta, alpha]);

    expect(text).toBe(dependencyNotices([alpha, zeta]));
    expect(text.indexOf('@scope/alpha 1.0.0\nLicense: MIT')).toBeGreaterThan(0);
    expect(text.indexOf('@scope/alpha')).toBeLessThan(text.indexOf('zeta 2.0.0\nLicense: ISC'));
    expect(text.indexOf('--- LICENSE ---\n\nMIT License text\n')).toBeLessThan(text.indexOf('--- NOTICE ---\n\nAlpha notice\n'));
    expect(text).toContain('(The package ships no license file.)');
    expect(text).not.toContain('\r');
  });
});
