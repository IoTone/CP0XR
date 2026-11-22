// CP0XR link: finds the Cardputer Zero over BLE, reads its join URL, opens the
// terminal WebSocket through the Cloudflare tunnel, and shows the output.
//
// The Cardputer runs `cp0xr -ble`, which advertises the CP0XR service for a
// window (2 minutes by default; `cp0xr ble` opens another). The service has
// one readable characteristic holding https://<host>/?t=<token>; the terminal
// stream is wss://<host>/ws?t=<token>.
//
// The Lens reads wss://<host>/grid?t=<token>: cp0xr runs the terminal
// emulator and sends changed rows as cells, which TermView draws.

import { makeGrabbable, TermView } from "./TermView";

require("LensStudio:InternetModule");

const SERVICE = "c87fa74c-c680-4aca-823b-6c09809b292b";
const URL_CHAR = "c06d56af-5130-494e-ab50-9659be173b64";

@component
export class Cp0xrLink extends BaseScriptComponent {
  @input
  bluetoothModule: Bluetooth.BluetoothCentralModule;

  @input
  @hint("The scene camera, to place the panel in front of the wearer")
  camera: SceneObject;

  @input
  @hint("A Text to copy the (monospace) font from")
  textTemplate: Text;

  @input
  @hint("Unlit material with a base texture, for the screen")
  material: Material;

  @input
  @hint("How far ahead the panel is placed, cm")
  distance: number = 100;

  @input
  @hint("Width of the screen, cm (about 50 fills the view at a metre)")
  widthCm: number = 48;

  @input
  @hint("Seconds to scan before trying again")
  scanSeconds: number = 20;

  @input
  @hint("Lens Studio only (it has no Bluetooth): join URL to connect to directly")
  previewUrl: string = "";

  private internet = require("LensStudio:InternetModule") as InternetModule;
  private panel: SceneObject;
  private status: Text;
  private view: TermView;
  private grabbable = false;
  private decoder = new TextDecoder("utf-8");
  private ws: WebSocket = null;
  private url = "";

  onAwake() {
    this.createEvent("OnStartEvent").bind(() => {
      this.build();
      if (global.deviceInfoSystem.isEditor() && this.previewUrl) this.connect(this.previewUrl);
      else this.findDevice();
    });
  }

  // ---- BLE: find the Cardputer and read the URL ------------------------

  private async findDevice() {
    for (;;) {
      this.say("SCANNING FOR CP0XR · RUN `cp0xr -ble` OR `cp0xr ble`");
      try {
        const filter = new Bluetooth.ScanFilter();
        filter.serviceUUID = SERVICE;
        const settings = new Bluetooth.ScanSettings();
        settings.timeoutSeconds = this.scanSeconds;
        settings.scanMode = Bluetooth.ScanMode.LowLatency;
        const found = await this.bluetoothModule.startScan([filter], settings, () => true);
        if (found) {
          print("[cp0xr] found " + (found.deviceName || "device") + " rssi " + found.rssi);
          const url = await this.readUrl(found.deviceAddress);
          if (url) {
            this.connect(url);
            return;
          }
        }
      } catch (e) {
        print("[cp0xr] scan: " + e);
        this.say("BLE: " + e);
      }
      await this.pause(2);
    }
  }

  private async readUrl(address: Uint8Array): Promise<string> {
    this.say("CONNECTING OVER BLE");
    const gatt = await this.bluetoothModule.connectGatt(address);
    try {
      for (const s of gatt.getServices()) {
        if (s.uuid.toLowerCase() !== SERVICE) continue;
        for (const c of s.getCharacteristics()) {
          if (c.uuid.toLowerCase() !== URL_CHAR) continue;
          const url = this.decoder.decode(await c.readValue()).trim();
          print("[cp0xr] join URL " + url);
          return url;
        }
      }
      this.say("NO CP0XR URL ON THAT DEVICE");
      return "";
    } finally {
      try { gatt.disconnect(); } catch (e) { /* already gone */ }
    }
  }

  // ---- WebSocket: the terminal stream ----------------------------------

  // https://host/?t=TOKEN  ->  wss://host/grid?t=TOKEN
  private wsUrl(join: string): string {
    const m = /^https?:\/\/([^/?#]+)\/?\?t=([0-9a-f]+)/.exec(join);
    if (!m) throw new Error("not a CP0XR URL: " + join);
    return "wss://" + m[1] + "/grid?t=" + m[2];
  }

  private connect(join: string) {
    this.url = join;
    let target: string;
    try {
      target = this.wsUrl(join);
    } catch (e) {
      this.say("" + e);
      return;
    }
    this.say("LINKING " + target.replace(/\?t=.*/, ""));
    const ws = this.internet.createWebSocket(target);
    ws.binaryType = "blob";
    this.ws = ws;
    ws.onopen = () => this.say("LINK UP");
    ws.onmessage = async (e: WebSocketMessageEvent) => {
      if (!(e.data instanceof Blob)) return;
      const t0 = Date.now();
      if (!this.view.apply(await e.data.bytes())) return;
      const ms = Date.now() - t0;
      if (ms > 50) print("[cp0xr] frame drawn in " + ms + " ms");
      this.placeStatus();
      if (!this.grabbable) {
        makeGrabbable(this.view.root, this.panel, this.widthCm, this.view.heightCm);
        this.grabbable = true;
      }
    };
    ws.onclose = () => {
      if (this.ws !== ws) return;
      this.say("LINK DOWN · RETRYING");
      this.later(3, () => this.connect(this.url));
    };
    ws.onerror = () => print("[cp0xr] websocket error");
  }

  // ---- scene -------------------------------------------------------------

  // World-locked: placed once in front of the wearer, where they can look at
  // it and walk around it.
  private build() {
    this.panel = global.scene.createSceneObject("CP0XR Panel");
    const cam = this.camera.getTransform();
    const fwd = cam.back;
    const flat = new vec3(fwd.x, 0, fwd.z).normalize();
    this.panel.getTransform().setWorldPosition(cam.getWorldPosition().add(flat.uniformScale(this.distance)).add(new vec3(0, -10, 0)));
    this.panel.getTransform().setWorldRotation(quat.lookAt(flat.uniformScale(-1), vec3.up()));
    this.view = new TermView(this.panel, this.material, this.widthCm);
    this.status = this.text("", 22, new vec3(0, 0, 0), new vec4(1, 0.16, 0.43, 1));
    this.placeStatus();
  }

  // The status line sits just above the screen.
  private placeStatus() {
    this.status.getSceneObject().getTransform().setLocalPosition(new vec3(0, this.view.heightCm / 2 + 2.5, 0));
  }

  private text(s: string, size: number, at: vec3, color: vec4): Text {
    const o = global.scene.createSceneObject("CP0XR Text");
    o.setParent(this.panel);
    o.getTransform().setLocalPosition(at);
    const t = o.createComponent("Component.Text") as Text;
    t.font = this.textTemplate.font;
    t.size = size;
    t.text = s;
    t.horizontalAlignment = HorizontalAlignment.Center;
    t.verticalAlignment = VerticalAlignment.Center;
    t.textFill.color = color;
    return t;
  }

  private say(s: string) {
    if (this.status) this.status.text = "CP0XR // " + s;
    print("[cp0xr] " + s);
  }

  private pause(seconds: number): Promise<void> {
    return new Promise((resolve) => this.later(seconds, resolve));
  }

  private later(seconds: number, fn: () => void) {
    const ev = this.createEvent("DelayedCallbackEvent");
    ev.bind(() => fn());
    ev.reset(seconds);
  }
}
