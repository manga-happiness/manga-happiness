import { renderSVG } from 'uqr';

/**
 * The QR code of `text` as an SVG data URL for an `<img>`, drawn in the browser (no request leaves
 * it) with medium error correction and the quiet zone authenticator apps expect.
 */
export function qrCodeDataUrl(text: string): string {
  const svg = renderSVG(text, { ecc: 'M', border: 4, pixelSize: 8 });

  return `data:image/svg+xml;base64,${btoa(svg)}`;
}
