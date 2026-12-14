import { spawn } from 'node:child_process';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

// Development only: runs libvips in the `vips` container of docker-compose-dev.yml for a backend
// on the host, through `MANGA_VIPS_COMMAND=node scripts/dev-vips.mjs`. The backend appends the tool
// and its arguments; paths under the host download directory become paths under `/downloads`.
export const container = 'manga-happiness-dev-vips';
export const containerDirectory = '/downloads';
export const tools = ['vips', 'vipsheader', 'manga-vips-split'];

/** The path module whose rules match the host that produced the arguments. */
export function hostPath(platform = process.platform) {
  return platform === 'win32' ? path.win32 : path.posix;
}

/** The absolute host download directory, resolved as the backend resolves it. */
export function downloadDirectory(environment = process.env, flavor = hostPath(), cwd = process.cwd()) {
  return flavor.resolve(cwd, environment.MANGA_DOWNLOAD_DIRECTORY || 'downloads');
}

/** Splits a libvips `[options]` suffix from a file name, as libvips does. */
function splitOptions(argument) {
  const start = argument.lastIndexOf('[');

  return argument.endsWith(']') && start > 0 ? [argument.slice(0, start), argument.slice(start)] : [argument, ''];
}

/**
 * The argument as the container sees it. Relative arguments (numbers, options, names) stay as they
 * are; an absolute path outside the download directory throws.
 */
export function translateArgument(argument, directory, flavor = hostPath(), acceptsOptions = true) {
  const [file, options] = acceptsOptions ? splitOptions(argument) : [argument, ''];

  if (!flavor.isAbsolute(file)) {
    return argument;
  }

  const relative = flavor.relative(directory, file);

  if (relative === '') {
    return `${containerDirectory}${options}`;
  }

  if (relative === '..' || relative.startsWith(`..${flavor.sep}`) || flavor.isAbsolute(relative)) {
    throw new Error(`Path outside the download directory ${directory}: ${file}`);
  }

  return `${containerDirectory}/${relative.split(flavor.sep).join('/')}${options}`;
}

/** The `docker exec` arguments for one tool call. */
export function dockerArguments(tool, argumentsOfTool, { directory, flavor = hostPath(), user } = {}) {
  if (!tools.includes(tool)) {
    throw new Error(`Unknown tool ${tool ?? '(none)'}; expected one of ${tools.join(', ')}`);
  }

  const translated = argumentsOfTool.map((argument) => translateArgument(argument, directory, flavor, tool !== 'manga-vips-split'));

  return ['exec', '-i', ...(user ? ['-u', user] : []), container, tool, ...translated];
}

/** Runs one tool call in the container and resolves with its exit code. */
export function runDevVips(
  argumentsOfScript,
  { environment = process.env, platform = process.platform, docker = ['docker'], cwd = process.cwd() } = {},
) {
  const flavor = hostPath(platform);
  const [tool, ...rest] = argumentsOfScript;
  // On Linux the files keep the host user as owner; Docker Desktop maps ownership by itself.
  const user = platform !== 'win32' && typeof process.getuid === 'function' ? `${process.getuid()}:${process.getgid()}` : undefined;
  let command;

  try {
    command = dockerArguments(tool, rest, { directory: downloadDirectory(environment, flavor, cwd), flavor, user });
  } catch (error) {
    process.stderr.write(`dev-vips: ${error.message}\n`);

    return Promise.resolve(2);
  }

  return new Promise((resolveCode) => {
    const child = spawn(docker[0], [...docker.slice(1), ...command], { stdio: 'inherit', windowsHide: true });

    child.on('error', (error) => {
      process.stderr.write(`dev-vips: cannot run ${docker[0]}: ${error.message}\n`);
      resolveCode(127);
    });
    child.on('close', (code, signal) => resolveCode(code ?? (signal ? 1 : 0)));
  });
}

if (process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url) {
  process.exitCode = await runDevVips(process.argv.slice(2));
}
