// SPEQR debug view: after each scan, shows the decoded region inside the guide
// frame for a few seconds, so you can see whether the code was in it, sharp and
// big enough. For development only; not part of the library.

import { SpeqrScanner } from "../SpeqrScanner";
import { SpeqrImage } from "../Speqr";

@component
export class SpeqrDebugView extends BaseScriptComponent {
  @input scanner: SpeqrScanner;

  @input
  @hint("Unlit material with a base texture")
  material: Material;

  @input
  @hint("Seconds the captured region stays on show")
  seconds: number = 3;

  private quad: SceneObject = null;
  private vis: RenderMeshVisual = null;
  private hideTimer: DelayedCallbackEvent;

  onAwake() {
    this.hideTimer = this.createEvent("DelayedCallbackEvent");
    this.hideTimer.bind(() => { if (this.quad) this.quad.enabled = false; });
    this.createEvent("OnStartEvent").bind(() => {
      this.scanner.onScanImage.add((img) => this.show(img));
    });
  }

  private show(img: SpeqrImage) {
    const root = this.scanner.guideRoot;
    if (!root) return;
    if (!this.quad) {
      const r = this.scanner.regionCm;
      this.quad = this.makeQuad(root, r.x, r.y);
    }
    // getPixels rows are bottom-up, which is what a procedural texture expects
    const tex = ProceduralTextureProvider.createWithFormat(img.width, img.height, TextureFormat.RGBA8Unorm);
    (tex.control as ProceduralTextureProvider).setPixels(0, 0, img.width, img.height, img.rgba);
    this.vis.mainMaterial.mainPass.baseTex = tex;
    this.quad.enabled = true;
    this.hideTimer.reset(this.seconds);
  }

  private makeQuad(parent: SceneObject, w: number, h: number): SceneObject {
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
    const o = global.scene.createSceneObject("SPEQR Debug View");
    o.setParent(parent);
    this.vis = o.createComponent("Component.RenderMeshVisual") as RenderMeshVisual;
    this.vis.mesh = b.getMesh();
    this.vis.mainMaterial = this.material.clone();
    this.vis.setRenderOrder(999);
    return o;
  }
}
