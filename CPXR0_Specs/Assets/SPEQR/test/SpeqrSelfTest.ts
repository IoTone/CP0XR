// SPEQR self-test: decodes bundled QR images and prints the results. Runs in
// Lens Studio Preview, so the decoder is checked without a camera.
//
// An image passes when its text matches `expect`, or when nothing is decoded
// from an image whose name contains "none".

import { decodeImage, readTexture } from "../Speqr";

@component
export class SpeqrSelfTest extends BaseScriptComponent {
  @input
  @hint("Pattern every QR test image must decode to")
  expect: string = "^https://[a-z0-9-]+\\.trycloudflare\\.com/\\?t=[0-9a-f]+$";

  @input @allowUndefined image1: Texture;
  @input @allowUndefined image2: Texture;
  @input @allowUndefined image3: Texture;
  @input @allowUndefined image4: Texture;
  @input @allowUndefined image5: Texture;
  @input @allowUndefined image6: Texture;

  onAwake() {
    this.createEvent("OnStartEvent").bind(() => this.run());
  }

  private run() {
    const want = new RegExp(this.expect);
    const images = [this.image1, this.image2, this.image3, this.image4, this.image5, this.image6].filter((t) => !!t);
    let pass = 0;
    for (const tex of images) {
      const none = /none/.test(tex.name);
      try {
        const t0 = Date.now();
        const img = readTexture(tex);
        const read = Date.now() - t0;
        const r = decodeImage(img);
        const ok = none ? !r : !!r && want.test(r.text);
        if (ok) pass++;
        print(`[speqr] ${ok ? "PASS" : "FAIL"} ${tex.name} ${img.width}x${img.height}: read ${read} ms, decode ${r ? r.ms + " ms -> " + JSON.stringify(r.text) : "-> no code"}`);
      } catch (e) {
        print(`[speqr] FAIL ${tex.name}: ${e}`);
      }
    }
    print(`[speqr] self-test ${pass}/${images.length} passed`);
  }
}
