/** One third-party npm package whose code the publication tool embedded in a source bundle. */
export interface BundledDependency {
  name: string;
  version: string;
  /** SPDX expression declared by the package, or `UNKNOWN` when it declares none. */
  license: string;
  /** License and notice files the package ships, by file name. */
  licenseFiles: { name: string; text: string }[];
}
