import { readFileSync } from 'node:fs';
import type { PackageManifest } from '@manga-happiness/runtime-protocol';

/** Parsed `--name value` options of a manual subcommand. */
export class CliArguments {
  private values = new Map<string, string>();
  private flags = new Set<string>();

  constructor(args: string[]) {
    for (let index = 0; index < args.length; index++) {
      const name = args[index]!;

      if (!name.startsWith('--')) {
        throw new Error(`Unexpected argument ${name}`);
      }

      const next = args[index + 1];

      if (next === undefined || next.startsWith('--')) {
        this.flags.add(name.slice(2));
      } else {
        this.values.set(name.slice(2), next);
        index++;
      }
    }
  }

  required(name: string): string {
    const value = this.values.get(name);

    if (value === undefined) {
      throw new Error(`Missing --${name}`);
    }

    return value;
  }

  optional(name: string): string | undefined {
    return this.values.get(name);
  }

  flag(name: string): boolean {
    return this.flags.has(name);
  }

  /** The stored revision a subcommand works on. */
  revision(): { hash: string; packageVersion: number; manifest: PackageManifest } {
    return {
      hash: this.required('hash'),
      packageVersion: Number(this.optional('package-version') ?? '1'),
      // `-` reads the manifest from stdin, so a containerized runner needs no shared file.
      manifest: JSON.parse(readFileSync(this.required('manifest') === '-' ? 0 : this.required('manifest'), 'utf8')) as PackageManifest,
    };
  }
}
