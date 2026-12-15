import { accessSync, constants } from 'node:fs';
import { delimiter, join } from 'node:path';

/** Runner and solver run on the same host; check its executables without starting a display or Chromium. */
export function remoteDisplayAvailable(): boolean {
  if (process.platform !== 'linux' || process.env.MANGA_SOLVER_HEADLESS === 'true') {
    return false;
  }

  const paths = (process.env.PATH ?? '').split(delimiter).filter(Boolean);

  return ['Xvfb', 'x11vnc'].every((program) =>
    paths.some((path) => {
      try {
        accessSync(join(path, program), constants.X_OK);

        return true;
      } catch {
        return false;
      }
    }),
  );
}
