// CP0XR link: finds the Cardputer Zero over BLE, reads its join URL, opens the
// terminal WebSocket through the Cloudflare tunnel, and shows the output.
//
// The Cardputer runs `cp0xr -ble`, which advertises the CP0XR service for a
// window (2 minutes by default; `cp0xr ble` opens another). The service has
// one readable characteristic holding https://<host>/?t=<token>; the terminal
// stream is wss://<host>/ws?t=<token>.
//
// This first version shows plain text (escape sequences stripped). A proper
// terminal renderer comes next.

require("LensStudio:InternetModule");

const SERVICE = "c87fa74c-c680-4aca-823b-6c09809b292b";
const URL_CHAR = "c06d56af-5130-494e-ab50-9659be173b64";
const COLS = 80;
const ROWS = 24;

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
  @hint("How far ahead the panel is placed, cm")
  distance: number = 110;

  @input
  @hint("Seconds to scan before trying again")
  scanSeconds: number = 20;

  private internet = require("LensStudio:InternetModule") as InternetModule;
  private panel: SceneObject;
  private status: Text;
  private screen: Text;
  private lines: string[] = [""];
  private decoder = new TextDecoder("utf-8");
  private ws: WebSocket = null;
  private url = "";

  onAwake() {
    this.createEvent("OnStartEvent").bind(() => {
      this.build();
      this.findDevice();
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

  // https://host/?t=TOKEN  ->  wss://host/ws?t=TOKEN
  private wsUrl(join: string): string {
    const m = /^https?:\/\/([^/?#]+)\/?\?t=([0-9a-f]+)/.exec(join);
    if (!m) throw new Error("not a CP0XR URL: " + join);
    return "wss://" + m[1] + "/ws?t=" + m[2];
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
      if (e.data instanceof Blob) {
        this.write(this.decoder.decode(await e.data.bytes()));
      } else if (/"t":"exit"/.test(e.data as string)) {
        this.say("SESSION ENDED");
      }
    };
    ws.onclose = () => {
      if (this.ws !== ws) return;
      this.say("LINK DOWN · RETRYING");
      this.later(3, () => this.connect(this.url));
    };
    ws.onerror = () => print("[cp0xr] websocket error");
  }

  // ---- a plain-text view of the stream ---------------------------------

  // Strips escape sequences and keeps the last ROWS lines. Good enough to
  // prove the link; the real renderer will parse the stream properly.
  private write(s: string) {
    s = s.replace(/\x1b\[[0-9;?]*[ -\/]*[@-~]/g, "").replace(/\x1b\][^\x07]*(\x07|\x1b\\)/g, "").replace(/\x1b./g, "");
    let line = this.lines.pop();
    for (const ch of s) {
      if (ch === "\n") { this.lines.push(line); line = ""; }
      else if (ch === "\r") { line = ""; }
      else if (ch === "\b") { line = line.slice(0, -1); }
      else if (ch >= " " || ch === "\t") { if (line.length < COLS) line += ch; }
    }
    this.lines.push(line);
    while (this.lines.length > ROWS) this.lines.shift();
    // Every line padded to the full width, so centred text keeps its columns.
    this.screen.text = this.lines.map((l) => (l + " ".repeat(COLS)).slice(0, COLS)).join("\n");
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
    this.status = this.text("STATUS", 22, new vec3(0, 26, 0), new vec4(1, 0.16, 0.43, 1));
    this.screen = this.text("", 16, new vec3(0, 0, 0), new vec4(0.36, 1, 0.78, 1));
    this.screen.verticalAlignment = VerticalAlignment.Center;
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
