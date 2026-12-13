import type { Impit } from 'impit';

/** What the runtime uses of the impit module, loaded at run time from the image or the package. */
export interface ImpitModule {
  Impit: typeof Impit;
}
