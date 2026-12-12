import { realpathSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { resolve, sep } from 'node:path';
import { pathToFileURL } from 'node:url';
import { selectPackageSource, SourceError } from '@manga-happiness/extractor-sdk';
import type { SourceFactory, SourceManifest } from '@manga-happiness/extractor-sdk';

const invalid = (message: string): never => {
  throw new SourceError('INVALID_SOURCE_PACKAGE', message);
};
const sdkRoots = new Set<string>();
const hostSdkUrl = import.meta.resolve('@manga-happiness/extractor-sdk');
let sdkResolverRegistered = false;

export function provideHostSdk(root: string): void {
  sdkRoots.add(pathToFileURL(resolve(root) + sep).href);

  // The loader names modules by their real path: a root given through a link or a Windows short
  // (8.3) name, such as RUNNER~1 in a CI temporary directory, must match by that path too.
  try {
    sdkRoots.add(pathToFileURL(realpathSync.native(root) + sep).href);
  } catch {
    // A root that does not exist yet holds no package to import.
  }

  if (sdkResolverRegistered) {
    return;
  }

  registerHooks({
    resolve(specifier, context, nextResolve) {
      if (
        specifier === '@manga-happiness/extractor-sdk' &&
        context.parentURL &&
        [...sdkRoots].some((prefix) => context.parentURL!.startsWith(prefix))
      ) {
        return { url: hostSdkUrl, shortCircuit: true };
      }

      return nextResolve(specifier, context);
    },
  });
  sdkResolverRegistered = true;
}
/**
 * Imports the source of one installation. A package exports its sources under `sources[id]`; only the one
 * the installation declared is selected. Each revision gets its own module instance.
 */
export async function importPackageFactory(
  stored: { directory: string; manifest: SourceManifest; packageVersion?: number },
  revision: string,
): Promise<SourceFactory> {
  const path = pathToFileURL(resolve(stored.directory, stored.manifest.entrypoint));

  path.searchParams.set('revision', revision);

  try {
    const module: Record<string, unknown> = await import(path.href);

    return selectPackageSource(module, stored.manifest).createSource;
  } catch (error) {
    if (error instanceof SourceError) {
      throw error;
    }

    return invalid('Compiled source entrypoint could not be imported');
  }
}
