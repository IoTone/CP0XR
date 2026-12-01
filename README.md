# CP0XR

A cyberpunk mixed-reality mirror of a Cardputer Zero terminal.

`cp0xr` runs your shell in a PTY, opens a Cloudflare quick tunnel, and prints a
QR code. Open that URL in a WebXR browser and the terminal appears as a floating
neon panel you can pinch and move.

## Run

```sh
make run            # build, tunnel, QR, then your shell
./bin/cp0xr qr      # inside the session: show the QR again
```

Flags:

| Flag | Meaning |
| --- | --- |
| `-no-tunnel` | Serve on localhost only |
| `-allow-input` | Let viewers type into the shell. Anyone with the URL can. Off by default |
| `-addr` | Listen address (default `127.0.0.1:7681`) |
| `-shell` | Shell to run (default `$SHELL`) |
| `-web DIR` | Serve the frontend from disk instead of the embedded copy |
| `-xr-config FILE` | JSON overrides for the XR look (see `cfg(...)` keys in `web/js`) |
| `-qr=false` | Skip the join QR and start the shell at once |
| `-ble` | Advertise the join URL over BLE, for the Spectacles Lens (Linux only) |
| `-lan` | If the tunnel fails, serve on the Wi-Fi address instead. Plain HTTP on the local network: works for the Lens-style native apps, not for WebXR, and is not encrypted |
| `-ble-window` | How long each BLE advertising window lasts (default `2m`, `0` = until exit) |

## Joining

- **WebXR browser:** scan the QR on the Cardputer's screen (phone, or the
  headset's own scanner) or open the printed URL.
- **Spectacles Lens (`CPXR0_Specs`):** run `cp0xr -ble`. The Cardputer
  advertises a BLE service for two minutes; the Lens finds it, reads the join
  URL from it and connects to the terminal stream. Inside the session,
  `cp0xr ble` advertises for another window. Advertising only in windows saves
  the Cardputer's battery. The Spectacles camera cannot read the QR: the LCD
  overexposes to flat white (see `docs/SPEQR.md`).

  BLE service `c87fa74c-c680-4aca-823b-6c09809b292b`, readable characteristic
  `c06d56af-5130-494e-ab50-9659be173b64` holding `https://<host>/?t=<token>`.
  The read is unauthenticated, so anyone in Bluetooth range during a window
  can read the URL, as anyone who can see the screen can read the QR.

- **Xreal Aura app (`android-xr/`):** the same BLE join as the Lens, as a
  native Android XR app. See [Android XR app](#android-xr-app-xreal-aura).

`cloudflared` must be on `PATH` for the tunnel. WebXR needs HTTPS, which the
tunnel provides; a plain LAN address will not enter XR.

## Layout

- `cmd/cp0xr` — PTY, WebSocket fan-out with replay, tunnel, QR, BLE beacon
  - `/ws` — the raw PTY byte stream (the WebXR page parses it with xterm.js)
  - `/grid` — a server-side terminal emulator (vt10x) sending only changed
    rows as ready-to-draw cells (format in `grid.go`); used by the Lens
    and the Android XR app
  - `POST /size?cols=N&rows=M` — a viewer with more room asks for a bigger
    terminal; the LCD then shows a window that follows the cursor (`size.go`).
    `cols=0`, or no viewer for a few seconds, gives the size back to the LCD
  - `POST /find` — blinks the LCD magenta for ten seconds and opens another
    BLE window, so the wearer can locate the Cardputer
- `tools/fontatlas` — bakes the Lens terminal font (Go Mono) into
  `CPXR0_Specs/Assets/CP0XR/TermFont.ts`
- `CPXR0_Specs/` — the Spectacles Lens
  - `Assets/CP0XR/Cp0xrLink.ts` — BLE discovery, `/grid` connection, panel
  - `Assets/CP0XR/TermView.ts` — draws `/grid` rows into a texture; pinch to move
  - `Assets/SPEQR/` — the QR scanner (works, but cannot read the LCD; see `docs/SPEQR.md`)
- `android-xr/` — the Android XR app for the Xreal Aura (Kotlin, Jetpack XR)
- `web/` — A-Frame 1.8 scene, embedded into the binary
  - `js/term-screen.js` — xterm.js parser painted to a canvas texture
  - `js/xr-ux.js` — panel anchoring, hand/controller pointers and grab, floor grid
  - `js/term-audio.js` — spatial ticks and bell through the Resonance room
  - `vendor/` — A-Frame, aframe-resonance-audio-component, xterm.js

## SSH access to the Cardputer Zero

SSH is off until you turn it on, and the device has no default user or password.

1. **Create a user and enable SSH.** Do either of these:
   - When flashing with [M5 Imager](https://github.com/CardputerZero/m5stack-imager/releases):
     set the username, password and Wi-Fi, and tick the SSH option.
   - On the device: the first-boot wizard asks for a username and network and
     offers to enable SSH. It is skipped if you set the user while flashing.

   If SSH prints "SSH may not work until a valid user has been set up", no user
   exists yet: finish the wizard on the device.

2. **Find the address.** The device shows its IP in the IP Panel and in the
   Settings app. It also announces itself over mDNS under its hostname, so
   `<hostname>.local` usually works (for a device named `Czero`, `czero.local`):

   ```sh
   dns-sd -B _workstation._tcp local.    # macOS: lists the device by name
   ping czero.local
   ```

3. **Install your SSH key** so logins need no password. You type the device
   password once:

   ```sh
   ls ~/.ssh/id_ed25519.pub || ssh-keygen -t ed25519    # make a key if you have none
   ssh-copy-id <user>@czero.local
   ```

4. **Add a host alias** to `~/.ssh/config` on your computer:

   ```
   Host czero
     HostName czero.local
     User <user>
   ```

5. **Check it:**

   ```sh
   ssh czero 'uname -m; cat /proc/fb'    # expect aarch64 and the LCD framebuffer
   ```

### Without Wi-Fi: ADB over USB

Move the USB switch to Slave (left), turn on Settings > Developer > ADB, and
connect the right-side USB-C port to your computer:

```sh
adb devices                 # run `adb kill-server` first if it says "no permissions"
adb push bin/cp0xr-linux-arm64 /opt/cp0xr
adb shell
```

## Run on the device

Install `cloudflared` once with the script in this repo. It needs no root: it
puts the official release in `~/.local/bin`, where `cp0xr` looks for it, and
running it again updates it.

```sh
ssh czero 'sh -s' < scripts/install-cloudflared.sh
```

Or by hand on the device:

1. `mkdir -p ~/.local/bin`
2. `curl -fL -o ~/.local/bin/cloudflared https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-arm64`
3. `chmod +x ~/.local/bin/cloudflared`
4. `~/.local/bin/cloudflared --version` should print a version.

Then deploy and run:

```sh
make device                                   # bin/cp0xr-linux-arm64
scp bin/cp0xr-linux-arm64 czero:.local/bin/cp0xr
ssh -t czero .local/bin/cp0xr                 # -t gives it a terminal
```

`cp0xr` paints the QR on the LCD and waits for a key before starting the shell.
The default `pi` user is in the `video` group, so no `sudo` is needed. Without
`cloudflared` the QR only encodes a localhost URL.

Over SSH the LCD is still showing the launcher, so the QR is painted on top of
whatever is there.

### One click, no SSH

`make package` builds `dist/cp0xr_<version>_arm64.deb`, which adds a **CP0XR**
entry to the Cardputer's launcher. Clicking it runs `cp0xr -ble -lan`: it opens the
tunnel (or, if Cloudflare refuses one, serves on the Wi-Fi address), advertises the join URL over BLE for two minutes and shows the QR.
Install it once (the device asks for your password):

```sh
make package DEVICE=pi@czero.local
ssh -t pi@czero.local 'sudo apt-get install -y /tmp/cp0xr-pkg/cp0xr_0.4.0_arm64.deb && systemctl --user restart APPLaunch.service'
```

`cloudflared` must already be installed for that user (see above).

## Android XR app (Xreal Aura)

`android-xr/` shows the Cardputer's terminal as a panel in the room. It needs
no input in normal use: it tries the last address, otherwise finds the
Cardputer over BLE, reads the join URL and holds the `/grid` stream open.

```sh
make android-test     # JVM unit tests
make android-run      # build, install on the attached glasses, launch
scripts/android-build log    # follow the app's log (tag CP0XR)
```

Needs the Android SDK (platform 36) and a JDK from 17 to 21; the script finds
Android Studio's. Library versions are pinned in `android-xr/app/build.gradle.kts`
because Jetpack XR is a developer preview.

- **Resizing:** drag a corner of the panel. The text keeps its size and the
  terminal gains or loses columns and rows to fit (20-200 by 5-60).
- **Controls** (bar under the screen): RESCAN, FIND, RECENTER, TEXT −/+, THEME,
  SOUND. TEXT changes the text size, which also changes how many cells fit.
  RECENTER returns the panel to where the app opened.
- **FIND** blinks the Cardputer's LCD and shows closeness from the Bluetooth
  signal, with a beep that rises in pitch as you get nearer. BLE gives range,
  not direction.
- **Themes:** Neon Grid, Amber CRT, Green Phosphor, Glass, Daylight, Sunset,
  Blueprint, Hazard, and Depth 3D. Depth draws each row as a 3D model
  (`GlbText.kt`, `DepthView.kt`) in front of the panel; the cursor row is
  nearest and other rows step back.
- **Development:** a debug build accepts
  `adb shell am start -n com.iotone.cp0xr/.MainActivity --es url '<join URL>' --es theme depth`
  to skip Bluetooth and pick a theme.

Not built yet: a notification when a Cardputer is nearby while the app is
closed, and head-tracked RECENTER.
