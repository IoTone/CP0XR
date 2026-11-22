// SPEQR — QR decoding for Spectacles Lenses. MIT License.
//
// The pure part: pixels in, text out. No scene, camera or UI here, so it can
// be tested on any texture. SpeqrScanner feeds it camera frames.

import jsQR from "./decode/index";

export interface SpeqrPoint { x: number; y: number }

export interface SpeqrResult {
  text: string;
  /** Corners in the decoded image's pixels, top-left origin: TL, TR, BR, BL. */
  corners: SpeqrPoint[];
  /** Decode time, ms. */
  ms: number;
  /** True when the code was only readable mirrored (a webcam preview). */
  mirrored?: boolean;
}

export interface SpeqrImage {
  /** RGBA, 4 bytes per pixel. */
  rgba: Uint8Array;
  width: number;
  height: number;
  /** True for getPixels() output, whose first row is the bottom of the image. */
  bottomUp: boolean;
}

/**
 * Decodes the first QR code in an RGBA image, or returns null.
 * Bottom-up images are flipped first: a QR read upside down in Y is a mirror
 * image, which a decoder rejects.
 */
export function decodeImage(img: SpeqrImage, tryInverted = false, tryMirrored = false): SpeqrResult | null {
  const r = decodeOnce(img, tryInverted, false);
  if (r || !tryMirrored) return r;
  // A webcam preview shows a mirror image, which no decoder accepts.
  return decodeOnce(img, tryInverted, true);
}

function decodeOnce(img: SpeqrImage, tryInverted: boolean, mirror: boolean): SpeqrResult | null {
  const t0 = Date.now();
  const { width: w, height: h } = img;
  let px: Uint8ClampedArray;
  if (img.bottomUp) {
    px = new Uint8ClampedArray(w * h * 4);
    const row = w * 4;
    for (let y = 0; y < h; y++) {
      px.set(img.rgba.subarray((h - 1 - y) * row, (h - y) * row), y * row);
    }
  } else if (mirror) {
    px = new Uint8ClampedArray(w * h * 4);
    px.set(img.rgba.subarray(0, w * h * 4));
  } else {
    px = new Uint8ClampedArray(img.rgba.buffer, img.rgba.byteOffset, w * h * 4);
  }
  if (mirror) {
    const u32 = new Uint32Array(px.buffer, px.byteOffset, w * h);
    for (let y = 0; y < h; y++) {
      const row = y * w;
      for (let a = row, b = row + w - 1; a < b; a++, b--) {
        const t = u32[a]; u32[a] = u32[b]; u32[b] = t;
      }
    }
  }
  const code = jsQR(px, w, h, { inversionAttempts: tryInverted ? "attemptBoth" : "dontInvert" });
  if (!code || !code.data) return null;
  const l = code.location;
  const unmirror = (p: SpeqrPoint) => ({ x: mirror ? w - 1 - p.x : p.x, y: p.y });
  return {
    text: code.data,
    corners: [l.topLeftCorner, l.topRightCorner, l.bottomRightCorner, l.bottomLeftCorner].map(unmirror),
    ms: Date.now() - t0,
    mirrored: mirror,
  };
}

/**
 * Reads a rectangle of a texture (top-left origin, in pixels) as RGBA.
 * Works for camera textures and file textures alike.
 */
export function readTexture(tex: Texture, x = 0, y = 0, w = -1, h = -1): SpeqrImage {
  const copy = ProceduralTextureProvider.createFromTexture(tex);
  const tw = copy.getWidth(), th = copy.getHeight();
  if (w < 0) w = tw - x;
  if (h < 0) h = th - y;
  const rgba = new Uint8Array(w * h * 4);
  // getPixels uses a bottom-left origin
  (copy.control as ProceduralTextureProvider).getPixels(x, th - y - h, w, h, rgba);
  return { rgba, width: w, height: h, bottomUp: true };
}
