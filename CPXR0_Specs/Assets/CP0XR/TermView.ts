// TermView — draws the CP0XR /grid stream into a texture on a floating panel.
//
// The server (cp0xr) runs the terminal emulator and sends changed rows as
// cells: character, 256-colour fg/bg and attributes (see cmd/cp0xr/grid.go).
// Each changed row is rasterised with the baked Go Mono atlas (TermFont.ts)
// and uploaded as one strip, so typing costs one row, not the whole screen.
//
// The glasses are additive: black is clear, so the default background is a
// faint blue tint that keeps the panel visible without hiding the room.

import { ALPHA_B64, CELL_H, CELL_W, CODE_RUNS } from "./TermFont";
import { Interactable } from "SpectaclesInteractionKit.lspkg/Components/Interaction/Interactable/Interactable";
import { InteractableManipulation } from "SpectaclesInteractionKit.lspkg/Components/Interaction/InteractableManipulation/InteractableManipulation";

type RGB = [number, number, number];

const DEFAULT_FG: RGB = [92, 255, 200];      // mint
const DEFAULT_BG: RGB = [6, 18, 34];         // faint blue, nearly clear on glass
const CURSOR: RGB = [255, 42, 109];          // magenta
const BASE16: RGB[] = [
  [10, 18, 32], [255, 42, 109], [57, 255, 136], [252, 238, 10], [43, 140, 255], [255, 79, 216], [5, 217, 232], [200, 244, 255],
  [74, 90, 120], [255, 107, 154], [141, 255, 184], [255, 247, 107], [122, 184, 255], [255, 155, 232], [125, 244, 255], [255, 255, 255],
];

function palette(): RGB[] {
  const p = BASE16.slice();
  const lv = [0, 95, 135, 175, 215, 255];
  for (let r = 0; r < 6; r++) for (let g = 0; g < 6; g++) for (let b = 0; b < 6; b++) p.push([lv[r], lv[g], lv[b]]);
  for (let i = 0; i < 24; i++) { const v = 8 + i * 10; p.push([v, v, v]); }
  return p;
}

function b64(s: string): Uint8Array {
  const A = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  const map = new Int16Array(128).fill(-1);
  for (let i = 0; i < 64; i++) map[A.charCodeAt(i)] = i;
  const clean = s.replace(/=+$/, "");
  const out = new Uint8Array(Math.floor(clean.length * 3 / 4));
  let v = 0, bits = 0, o = 0;
  for (let i = 0; i < clean.length; i++) {
    v = (v << 6) | map[clean.charCodeAt(i)];
    bits += 6;
    if (bits >= 8) { bits -= 8; out[o++] = (v >> bits) & 255; }
  }
  return out;
}

export interface GridFrame { cols: number; rows: number; cx: number; cy: number; cursor: boolean }

export class TermView {
  readonly root: SceneObject;
  private alpha = b64(ALPHA_B64);
  private glyph = new Map<number, number>();   // code point -> glyph index
  private pal = palette();
  private cols = 0;
  private rows = 0;
  private cells: Uint8Array[] = [];             // last cells per row (cols*5)
  private tex: Texture = null;
  private quad: SceneObject = null;
  private vis: RenderMeshVisual = null;
  private rowBuf: Uint8Array = null;
  private cx = -1;
  private cy = -1;
  private cursorOn = false;

  constructor(parent: SceneObject, private material: Material, private widthCm: number) {
    let i = 0;
    for (let r = 0; r < CODE_RUNS.length; r += 2) {
      for (let k = 0; k < CODE_RUNS[r + 1]; k++) this.glyph.set(CODE_RUNS[r] + k, i++);
    }
    this.root = global.scene.createSceneObject("CP0XR Screen");
    this.root.setParent(parent);
  }

  /** Height of the panel in cm, once the size is known. */
  get heightCm(): number {
    return this.cols ? this.widthCm * (this.rows * CELL_H) / (this.cols * CELL_W) : this.widthCm * 0.6;
  }

  /** Applies one binary /grid frame. Returns false if it is not one. */
  apply(b: Uint8Array): boolean {
    if (b.length < 13 || b[0] !== 0x47 || b[1] !== 1) return false;
    const u16 = (o: number) => b[o] | (b[o + 1] << 8);
    const cols = u16(2), rows = u16(4);
    if (cols !== this.cols || rows !== this.rows) this.resize(cols, rows);
    const dirty = new Set<number>();
    let n = u16(11), o = 13;
    const rowBytes = cols * 5;
    while (n-- > 0 && o + 2 + rowBytes <= b.length) {
      const y = u16(o);
      o += 2;
      if (y < rows) {
        this.cells[y] = b.slice(o, o + rowBytes);
        dirty.add(y);
      }
      o += rowBytes;
    }
    const cx = u16(6), cy = u16(8), on = (b[10] & 1) !== 0;
    if (cx !== this.cx || cy !== this.cy || on !== this.cursorOn) {
      if (this.cy >= 0 && this.cy < rows) dirty.add(this.cy);
      if (cy < rows) dirty.add(cy);
      this.cx = cx;
      this.cy = cy;
      this.cursorOn = on;
    }
    dirty.forEach((y) => this.drawRow(y));
    return true;
  }

  private resize(cols: number, rows: number) {
    this.cols = cols;
    this.rows = rows;
    this.cells = [];
    for (let y = 0; y < rows; y++) this.cells.push(new Uint8Array(cols * 5));
    const w = cols * CELL_W, h = rows * CELL_H;
    this.tex = ProceduralTextureProvider.createWithFormat(w, h, TextureFormat.RGBA8Unorm);
    this.rowBuf = new Uint8Array(w * CELL_H * 4);
    if (this.quad) this.quad.destroy();
    this.quad = this.makeQuad(this.widthCm, this.heightCm);
    this.cx = this.cy = -1;
    // no blank pass: the server sends every row after a size change
    print(`[cp0xr] screen ${cols}x${rows}, texture ${w}x${h}`);
  }

  // Rasterises one row of cells and uploads it as a strip.
  private drawRow(y: number) {
    const cols = this.cols, W = cols * CELL_W, buf = this.rowBuf, cells = this.cells[y];
    for (let x = 0; x < cols; x++) {
      const o = x * 5;
      const code = cells[o] | (cells[o + 1] << 8);
      const attr = cells[o + 4];
      let fg = attr & 32 ? DEFAULT_FG : this.pal[cells[o + 2]];
      let bg = attr & 64 ? DEFAULT_BG : this.pal[cells[o + 3]];
      if (attr & 1) { const t = fg; fg = bg === DEFAULT_BG ? [0, 0, 0] : bg; bg = t; }
      if (this.cursorOn && x === this.cx && y === this.cy) { bg = CURSOR; fg = [0, 0, 0]; }
      let g = this.glyph.get(code);
      if (g === undefined) g = code === 0 || code === 32 ? this.glyph.get(32) : this.glyph.get(63);
      const base = g * CELL_W * CELL_H;
      for (let py = 0; py < CELL_H; py++) {
        // procedural textures start at the bottom row
        let p = ((CELL_H - 1 - py) * W + x * CELL_W) * 4;
        const underline = (attr & 2) !== 0 && py === CELL_H - 2;
        for (let px = 0; px < CELL_W; px++) {
          const a = underline ? 255 : this.alpha[base + py * CELL_W + px];
          buf[p++] = bg[0] + (((fg[0] - bg[0]) * a) >> 8);
          buf[p++] = bg[1] + (((fg[1] - bg[1]) * a) >> 8);
          buf[p++] = bg[2] + (((fg[2] - bg[2]) * a) >> 8);
          buf[p++] = 255;
        }
      }
    }
    const H = this.rows * CELL_H;
    (this.tex.control as ProceduralTextureProvider).setPixels(0, H - (y + 1) * CELL_H, W, CELL_H, buf);
  }

  // The screen quad; pinch and drag it to move the panel.
  private makeQuad(w: number, h: number): SceneObject {
    const b = new MeshBuilder([
      { name: "position", components: 3 },
      { name: "texture0", components: 2 },
    ]);
    b.topology = MeshTopology.Triangles;
    b.indexType = MeshIndexType.UInt16;
    const x = w / 2, y = h / 2;
    b.appendVerticesInterleaved([-x, -y, 0, 0, 0, x, -y, 0, 1, 0, x, y, 0, 1, 1, -x, y, 0, 0, 1]);
    b.appendIndices([0, 1, 2, 0, 2, 3]);
    b.updateMesh();
    const o = global.scene.createSceneObject("CP0XR Screen Quad");
    o.setParent(this.root);
    this.vis = o.createComponent("Component.RenderMeshVisual") as RenderMeshVisual;
    this.vis.mesh = b.getMesh();
    this.vis.mainMaterial = this.material.clone();
    this.vis.mainMaterial.mainPass.baseTex = this.tex;
    return o;
  }
}

/** Makes `target` grabbable by pinching `holder`'s w x h cm area. */
export function makeGrabbable(holder: SceneObject, target: SceneObject, w: number, h: number) {
  try {
    const col = holder.createComponent("Physics.ColliderComponent") as ColliderComponent;
    const shape = Shape.createBoxShape();
    shape.size = new vec3(w, h, 1);
    col.shape = shape;
    holder.createComponent(Interactable.getTypeName());
    const m = holder.createComponent(InteractableManipulation.getTypeName()) as InteractableManipulation;
    m.setManipulateRoot(target.getTransform());
  } catch (e) {
    print("[cp0xr] panel is not grabbable: " + e);
  }
}
