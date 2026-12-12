// A stand-in for the libvips tools in VipsImageEngineTest, used as the command prefix:
// `node fake-vips.mjs <mode> <pixels> <tool> <arguments...>`, <pixels> holding `pixel.jpg`, `pixel.webp` and `pixel.png`. Every mode writes warnings and noise to
// stderr, as libvips does, so the engine must decide by the exit code alone.
//   ok:      `vips copy|crop` copies the pixel of the output's format to it, `vipsheader -a` describes a 1x1 image.
//   no-webp: like ok, but writing a `.webp` output fails as a libvips without the WebP saver does.
//   no-png:  like ok, but writing a `.png` output fails as a libvips without the PNG saver does.
//   slow:    `vips copy|crop` writes part of the output, then waits forever (cancellation tests).
//   noisy:   like ok, after writing 1 MiB to stderr and stdout (a full pipe must not block the engine).
import { copyFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import process from 'node:process';
import { setInterval } from 'node:timers';

const [mode, pixels, tool, ...rest] = process.argv.slice(2);
const file = (argument) => argument.replace(/\[[^\]]*\]$/, '');

process.stderr.write('(vips:1): VIPS-WARNING **: heifload: ignoring nclx profile\n');

if (mode === 'noisy') {
  process.stderr.write('x'.repeat(1024 * 1024));
  process.stdout.write('y'.repeat(1024 * 1024));
}

if (tool === 'vipsheader') {
  process.stdout.write(`${file(rest.at(-1))}: 1x1 uchar, 3 bands, srgb, jpegload\nwidth: 1\nheight: 1\nbands: 3\n`);
  process.exit(0);
}

if (tool !== 'vips') {
  process.exit(127);
}

if (rest[0] === '--version') {
  process.stdout.write('vips-8.15.1\n');
  process.exit(0);
}

const operation = rest.find((argument) => argument === 'copy' || argument === 'crop');
const output = file(rest[rest.indexOf(operation) + 2]);

if ((mode === 'no-webp' && output.endsWith('.webp')) || (mode === 'no-png' && output.endsWith('.png'))) {
  process.stderr.write(`VipsForeignSave: "${output}" is not a known file format\n`);
  process.exit(1);
}

if (mode === 'slow') {
  writeFileSync(output, 'partial');
  setInterval(() => {}, 1000);
} else {
  copyFileSync(path.join(pixels, `pixel${path.extname(output)}`), output);
  process.exit(0);
}
