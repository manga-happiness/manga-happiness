// Preloaded with `--import`: reports on stderr whenever anything resolves the Playwright package.
import { registerHooks } from 'node:module';

registerHooks({
  resolve(specifier, context, next) {
    if (specifier === 'playwright' || specifier.startsWith('playwright/') || specifier === 'playwright-core') {
      process.stderr.write('PLAYWRIGHT_LOADED\n');
    }

    return next(specifier, context);
  },
});
