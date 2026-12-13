import { SourceError } from '@manga-happiness/extractor-sdk';
import type { ImpitModule } from './impit-module.js';
import { IMPIT_VERSION } from './impit-profiles.js';

const loads = new Map<string, Promise<ImpitModule>>();

/**
 * Loads impit once per entry: the module URL the host names (a runner release gets the image's copy) or the
 * installed package. A failure is a typed error that names the platform; there is no fallback client.
 */
export function loadImpit(entry: string | undefined = process.env.MANGA_IMPIT_ENTRY || undefined): Promise<ImpitModule> {
  const specifier = entry ?? 'impit';
  let load = loads.get(specifier);

  if (!load) {
    load = importImpit(specifier);
    loads.set(specifier, load);
    load.catch(() => loads.delete(specifier));
  }

  return load;
}

async function importImpit(specifier: string): Promise<ImpitModule> {
  try {
    const module = (await import(specifier)) as Partial<ImpitModule> & { default?: Partial<ImpitModule> };
    const Impit = module.Impit ?? module.default?.Impit;

    if (typeof Impit !== 'function') {
      throw new TypeError('The module does not export the Impit client');
    }

    return { Impit };
  } catch (error) {
    throw new SourceError(
      'UNSUPPORTED_CAPABILITY',
      `The browser-like HTTP client (impit ${IMPIT_VERSION}) could not be loaded for ${process.platform}-${process.arch}; sources cannot be reached without it`,
      { client: 'impit', version: IMPIT_VERSION, platform: process.platform, arch: process.arch },
      { cause: error },
    );
  }
}
