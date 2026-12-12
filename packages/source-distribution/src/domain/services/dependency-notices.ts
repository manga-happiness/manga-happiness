import type { BundledDependency } from '../models/publication/bundled-dependency.js';

/** Package path of the notices the publication tool writes for bundled npm dependencies. */
export const dependencyNoticesPath = 'DEPENDENCY_NOTICES.txt';

/**
 * Plain-text notices for the npm dependencies embedded in a source bundle: name, version, declared license and
 * every license or notice text the dependency ships. Sorted so the same dependencies always give the same bytes.
 */
export function dependencyNotices(dependencies: readonly BundledDependency[]): string {
  const rule = '='.repeat(72);
  const sections = [...dependencies]
    .sort((left, right) => compare(left.name, right.name) || compare(left.version, right.version))
    .map((dependency) => {
      const files = [...dependency.licenseFiles].sort((left, right) => compare(left.name, right.name));
      const texts = files.length
        ? files.map((file) => `--- ${file.name} ---\n\n${file.text.replaceAll('\r\n', '\n').trimEnd()}\n`)
        : ['(The package ships no license file.)\n'];

      return [`${rule}\n${dependency.name} ${dependency.version}\nLicense: ${dependency.license}\n${rule}\n`, ...texts].join('\n');
    });

  return [
    'Third-party npm packages bundled in this source package.\n',
    'The Manga Happiness extractor SDK is not bundled: the host that runs the source provides it.\n',
    ...sections,
  ].join('\n');
}

function compare(left: string, right: string): number {
  return left < right ? -1 : left > right ? 1 : 0;
}
