// SPEQR — QR scanning from the Spectacles colour camera. MIT License.
//
// One scan per call to scan(), typically from a button: continuous scanning
// stalls the Lens, because decoding is synchronous and takes hundreds of ms
// on the device.
//
// A head-locked frame of corner marks shows the region that is decoded, with
// a status line under it. On the device each scan takes a high-resolution
// still (3200x2400): the camera is wide (about 93 x 77 degrees), so a small
// code needs the pixels. Lens Studio Preview has no stills, so there the
// latest live frame is used; the webcam preview is mirrored, so a mirrored
// read is tried too.
//
// Uses the camera, so a Lens that also uses the internet asks the wearer for
// permission once at launch.

import { decodeImage, readTexture, SpeqrImage, SpeqrResult } from "./Speqr";

export type SpeqrState = "ready" | "scanning" | "found" | "none" | "rejected" | "error";

export interface SpeqrStatus { state: SpeqrState; hint: string }

/** Minimal event: add() returns a function that removes the listener. */
export class SpeqrEvent<T> {
  private fns: ((v: T) => void)[] = [];
  add(fn: (v: T) => void): () => void {
    this.fns.push(fn);
    return () => { this.fns = this.fns.filter((f) => f !== fn); };
  }
  emit(v: T) { this.fns.slice().forEach((f) => f(v)); }
}

@component
export class SpeqrScanner extends BaseScriptComponent {
  @input
  @hint("The scene camera (it follows the head)")
  camera: SceneObject;

  @input
  @hint("Text to copy for the frame and status (its font should have box-drawing characters)")
  @allowUndefined
  textTemplate: Text;

  @input
  @hint("Width of the scanned region, degrees")
  regionWidthDeg: number = 18;

  @input
  @hint("Height of the scanned region, degrees")
  regionHeightDeg: number = 18;

  @input
  @hint("On the device, scan a high-resolution still instead of the live feed")
  useStill: boolean = false;

  @input
  @hint("Smaller side of the live feed when it is used, px (the device may cap it)")
  liveResolution: number = 2400;

  @input
  @hint("Regular expression the text must match; empty accepts any code")
  accept: string = "";

  @input
  @hint("Distance of the guide frame, cm")
  guideDistance: number = 50;

  @input
  @hint("Show the guide when the Lens starts")
  showOnStart: boolean = true;

  readonly onResult = new SpeqrEvent<SpeqrResult>();
  readonly onStatus = new SpeqrEvent<SpeqrStatus>();
  /** The region decoded by each scan, for showing what the camera saw. */
  readonly onScanImage = new SpeqrEvent<SpeqrImage>();

  private cameraModule = require("LensStudio:CameraModule") as CameraModule;
  private liveTex: Texture = null;
  private stillWorks = true;
  private busy = false;
  private guide: SceneObject = null;
  private status: Text = null;

  onAwake() {
    // Camera requests are not allowed during onAwake. Other components may
    // use guideRoot from their own OnStartEvent, so the guide is built here.
    this.buildGuide();
    this.createEvent("OnStartEvent").bind(() => {
      this.logCamera();
      if (this.showOnStart) this.show(); else this.hide();
    });
    this.createEvent("LateUpdateEvent").bind(() => this.follow());
  }

  /** The head-locked object at the centre of the region; children may be added. */
  get guideRoot(): SceneObject { return this.guide; }

  /** Size of the region at guideDistance, cm. */
  get regionCm(): vec2 {
    const d = this.guideDistance, rad = Math.PI / 180;
    return new vec2(2 * d * Math.tan(this.regionWidthDeg * rad / 2), 2 * d * Math.tan(this.regionHeightDeg * rad / 2));
  }

  get scanning(): boolean { return this.busy; }

  show() {
    if (this.guide) this.guide.enabled = true;
    if (!this.busy) this.setStatus("ready", "AIM, THEN SCAN");
  }

  hide() {
    if (this.guide) this.guide.enabled = false;
  }

  /** Takes one picture and decodes the region. Resolves to null if no accepted code. */
  async scan(): Promise<SpeqrResult | null> {
    if (this.busy) return null;
    this.busy = true;
    this.setStatus("scanning", "HOLD STILL");
    try {
      const t0 = Date.now();
      const tex = await this.capture();
      const shot = Date.now() - t0;
      const w = tex.getWidth(), h = tex.getHeight();
      const box = this.regionInImage(w, h);
      if (!box) {
        this.setStatus("none", "CODE NOT IN THE CAMERA'S VIEW");
        return null;
      }
      const [x, y, rw, rh] = box;
      this.logProjections(w, h);
      const img = readTexture(tex, x, y, rw, rh);
      this.onScanImage.emit(img);
      const t1 = Date.now();
      const r = decodeImage(img, false, true);
      print(`[speqr] scan: ${rw}x${rh} at ${x},${y} of ${w}x${h}, capture ${shot} ms, decode ${Date.now() - t1} ms` + (r ? " -> " + JSON.stringify(r.text) + (r.mirrored ? " (mirrored)" : "") : " -> no code"));
      if (!r) {
        this.setStatus("none", "NO CODE // CLOSER, OR STEADIER");
        return null;
      }
      if (this.accept && !new RegExp(this.accept).test(r.text)) {
        this.setStatus("rejected", "NOT A CODE FOR THIS LENS");
        return null;
      }
      r.corners = r.corners.map((p) => ({ x: p.x + x, y: p.y + y }));
      this.setStatus("found", "GOT IT");
      this.onResult.emit(r);
      return r;
    } catch (e) {
      print("[speqr] scan failed: " + e);
      this.setStatus("error", "SCAN FAILED: " + e);
      return null;
    } finally {
      this.busy = false;
    }
  }

  // ---- camera ----------------------------------------------------------

  // A still on the device; the next live frame where stills are unavailable.
  private async capture(): Promise<Texture> {
    if (this.useStill && this.stillWorks) {
      try {
        const frame = await this.cameraModule.requestImage(CameraModule.createImageRequest());
        return frame.texture;
      } catch (e) {
        this.stillWorks = false;
        print("[speqr] no still image (" + e + "); using the live feed");
      }
    }
    if (!this.liveTex) this.liveTex = this.requestLive(this.liveResolution);
    const provider = this.liveTex.control as CameraTextureProvider;
    return new Promise<Texture>((resolve) => {
      let reg: EventRegistration = null;
      let skip = 2;                                   // let the feed settle first
      reg = provider.onNewFrame.add(() => {
        if (skip-- > 0) return;
        provider.onNewFrame.remove(reg);
        resolve(this.liveTex);
      });
    });
  }

  // Requests the feed at `size`, or at the largest size the device allows if
  // that is too big (it says so in the error, e.g. "max supported (479)").
  private requestLive(size: number): Texture {
    const req = CameraModule.createCameraRequest();
    req.cameraId = CameraModule.CameraId.Default_Color;
    req.imageSmallerDimension = size;
    try {
      return this.cameraModule.requestCamera(req);
    } catch (e) {
      const max = /max supported \((\d+)\)/.exec("" + e);
      if (!max || +max[1] >= size) throw e;
      print(`[speqr] live feed: ${size} px not allowed, using ${max[1]}`);
      req.imageSmallerDimension = +max[1];
      return this.cameraModule.requestCamera(req);
    }
  }

  // The guide frame's corners, projected into the camera image, as a pixel
  // box [x, y, w, h] with a top-left origin. The colour camera sits to one
  // side of the eyes and points its own way, so the middle of its picture is
  // not the middle of the view (see the Spectacles Crop sample). Null when
  // the frame is wholly outside the picture.
  private regionInImage(w: number, h: number): [number, number, number, number] | null {
    const r = this.regionCm, gx = r.x / 2, gy = r.y / 2;
    const toCam = this.camera.getTransform().getInvertedWorldTransform();
    const guide = this.guide.getTransform().getWorldTransform();
    let dev: DeviceCamera;
    try {
      dev = global.deviceInfoSystem.getTrackingCameraForId(CameraModule.CameraId.Default_Color);
    } catch (e) {
      dev = null;
    }
    const pts = [[-gx, gy], [gx, gy], [gx, -gy], [-gx, -gy]].map(([px, py]) => {
      if (!dev) return [(0.5 + px / (2 * gx) * 0.3) * w, (0.5 - py / (2 * gy) * 0.3) * h];
      const uv = dev.project(toCam.multiplyPoint(guide.multiplyPoint(new vec3(px, py, 0))));
      return [uv.x * w, uv.y * h];
    });
    const clamp = (v: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, v));
    const x0 = clamp(Math.floor(Math.min(...pts.map((p) => p[0]))), 0, w);
    const x1 = clamp(Math.ceil(Math.max(...pts.map((p) => p[0]))), 0, w);
    const y0 = clamp(Math.floor(Math.min(...pts.map((p) => p[1]))), 0, h);
    const y1 = clamp(Math.ceil(Math.max(...pts.map((p) => p[1]))), 0, h);
    if (x1 - x0 < 16 || y1 - y0 < 16) return null;
    return [x0, y0, x1 - x0, y1 - y0];
  }

  // Diagnostic: where the frame lands in the picture for each camera id.
  private logProjections(w: number, h: number) {
    const ids: [string, CameraModule.CameraId][] = [
      ["default", CameraModule.CameraId.Default_Color],
      ["left", CameraModule.CameraId.Left_Color],
      ["right", CameraModule.CameraId.Right_Color],
    ];
    const r = this.regionCm;
    const toCam = this.camera.getTransform().getInvertedWorldTransform();
    const centre = this.guide.getTransform().getWorldPosition();
    const parts = ids.map(([name, id]) => {
      try {
        const uv = global.deviceInfoSystem.getTrackingCameraForId(id).project(toCam.multiplyPoint(centre));
        return `${name} ${Math.round(uv.x * w)},${Math.round(uv.y * h)}`;
      } catch (e) {
        return `${name} n/a`;
      }
    });
    print(`[speqr] frame centre in picture: ${parts.join("; ")} (region ${r.x.toFixed(1)}x${r.y.toFixed(1)} cm)`);
  }

  // Logs what the device actually offers: resolution and field of view.
  private logCamera() {
    try {
      const dev = global.deviceInfoSystem.getTrackingCameraForId(CameraModule.CameraId.Default_Color);
      const res = dev.resolution, f = dev.focalLength;
      const fov = (n: number, fl: number) => (2 * Math.atan(n / 2 / fl) * 180 / Math.PI).toFixed(1);
      print(`[speqr] colour camera ${res.x}x${res.y}, FOV ${fov(res.x, f.x)}x${fov(res.y, f.y)} deg; region ${this.regionWidthDeg}x${this.regionHeightDeg} deg`);
    } catch (e) {
      print("[speqr] camera info unavailable: " + e);
    }
  }

  // ---- guide frame -----------------------------------------------------

  // Corner marks at the edges of the region, a status line under it.
  private buildGuide() {
    if (this.guide || !this.camera || !this.textTemplate) return;
    this.guide = global.scene.createSceneObject("SPEQR Guide");
    const r = this.regionCm, x = r.x / 2, y = r.y / 2;
    const marks: [string, number, number][] = [["┌", -x, y], ["┐", x, y], ["┘", x, -y], ["└", -x, -y]];
    marks.forEach(([m, mx, my]) => this.makeText(m, 48, new vec3(mx, my, 0)));
    this.status = this.makeText("", 16, new vec3(0, -y - 1.6, 0));
  }

  private makeText(s: string, size: number, at: vec3): Text {
    const o = global.scene.createSceneObject("SPEQR Text");
    o.setParent(this.guide);
    o.getTransform().setLocalPosition(at);
    const t = o.createComponent("Component.Text") as Text;
    t.font = this.textTemplate.font;
    t.size = size;
    t.text = s;
    t.horizontalAlignment = HorizontalAlignment.Center;
    t.verticalAlignment = VerticalAlignment.Center;
    t.textFill.color = new vec4(0.02, 0.85, 0.91, 1);   // cyan
    t.depthTest = false;
    t.setRenderOrder(1000);
    return t;
  }

  // Head-locked straight ahead of the wearer; it holds still during a scan so
  // its corners can be projected into the picture.
  private follow() {
    if (!this.guide || !this.guide.enabled || !this.camera || this.busy) return;
    const cam = this.camera.getTransform();
    const p = cam.getWorldPosition().add(cam.back.uniformScale(this.guideDistance));
    const tr = this.guide.getTransform();
    tr.setWorldPosition(p);
    tr.setWorldRotation(cam.getWorldRotation());
  }

  private setStatus(state: SpeqrState, hint: string) {
    if (this.status) this.status.text = "SPEQR // " + hint;
    print("[speqr] " + state + ": " + hint);
    this.onStatus.emit({ state, hint });
  }
}
