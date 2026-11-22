// A SCAN button under the SPEQR guide: pinch it (or click it in Preview) to
// take one scan. Uses the Spectacles Interaction Kit, so it lives outside the
// library; a Lens can call scanner.scan() from any control of its own.

import { Interactable } from "SpectaclesInteractionKit.lspkg/Components/Interaction/Interactable/Interactable";
import { SpeqrScanner } from "../SpeqrScanner";

const W = 9, H = 3.2;    // cm at the guide's distance

@component
export class SpeqrScanButton extends BaseScriptComponent {
  @input scanner: SpeqrScanner;

  @input
  @hint("Unlit material with a base texture")
  material: Material;

  @input
  @hint("Text to copy the font from")
  textTemplate: Text;

  private label: Text;

  onAwake() {
    this.createEvent("OnStartEvent").bind(() => this.build());
  }

  private build() {
    const root = this.scanner.guideRoot;
    if (!root) { print("[speqr] scan button: the scanner has no guide"); return; }
    const o = global.scene.createSceneObject("SPEQR Scan Button");
    o.setParent(root);
    o.getTransform().setLocalPosition(new vec3(0, -this.scanner.regionCm.y / 2 - 5.5, 0));

    // a translucent magenta plate
    const tex = ProceduralTextureProvider.createWithFormat(1, 1, TextureFormat.RGBA8Unorm);
    (tex.control as ProceduralTextureProvider).setPixels(0, 0, 1, 1, new Uint8Array([255, 42, 109, 170]));
    const b = new MeshBuilder([{ name: "position", components: 3 }, { name: "texture0", components: 2 }]);
    b.topology = MeshTopology.Triangles;
    b.indexType = MeshIndexType.UInt16;
    const x = W / 2, y = H / 2;
    b.appendVerticesInterleaved([-x, -y, 0, 0, 0, x, -y, 0, 1, 0, x, y, 0, 1, 1, -x, y, 0, 0, 1]);
    b.appendIndices([0, 1, 2, 0, 2, 3]);
    b.updateMesh();
    const vis = o.createComponent("Component.RenderMeshVisual") as RenderMeshVisual;
    vis.mesh = b.getMesh();
    vis.mainMaterial = this.material.clone();
    vis.mainMaterial.mainPass.baseTex = tex;
    vis.setRenderOrder(1000);

    const lo = global.scene.createSceneObject("Label");
    lo.setParent(o);
    lo.getTransform().setLocalPosition(new vec3(0, 0, 0.2));
    this.label = lo.createComponent("Component.Text") as Text;
    this.label.font = this.textTemplate.font;
    this.label.size = 24;
    this.label.text = "SCAN";
    this.label.horizontalAlignment = HorizontalAlignment.Center;
    this.label.verticalAlignment = VerticalAlignment.Center;
    this.label.textFill.color = new vec4(1, 1, 1, 1);
    this.label.depthTest = false;
    this.label.setRenderOrder(1001);

    const col = o.createComponent("Physics.ColliderComponent") as ColliderComponent;
    const shape = Shape.createBoxShape();
    shape.size = new vec3(W, H, 0.4);
    col.shape = shape;
    const it = o.createComponent(Interactable.getTypeName()) as Interactable;
    it.onTriggerEnd.add(() => this.press());
  }

  private async press() {
    if (this.scanner.scanning) return;
    this.label.text = "...";
    const r = await this.scanner.scan();
    this.label.text = "SCAN";
    if (r) print("[speqr] result " + r.text);
  }
}
