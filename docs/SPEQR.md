# SPEQR — QR scanning for Spectacles Lenses

SPEQR is a standalone Lens Studio asset that finds and decodes QR codes in the
Spectacles camera feed. Its first user is CPXR0_Specs, which scans the QR that
`cp0xr` paints on the Cardputer Zero LCD and connects to its WebSocket. It must
not depend on CP0XR, so it can be dropped into any Lens.

Status (2026-11-22): **paused for the Spectacles Lens.** The decoder works
(phase 1), and a button-driven scanner runs on the glasses, but the Cardputer's
LCD overexposes in the Spectacles camera: the screen comes out flat white, so
no code is visible to decode. The Lens will get the URL over BLE instead (see
the README). The QR stays the way in for WebXR browsers, which scan it with a
phone or the headset's own scanner. Code: `CPXR0_Specs/Assets/SPEQR/`.

What the glasses showed (2026-11-22):

- Colour camera 1008x756 reported, 92.9 x 76.6 degree field of view, landscape;
  live feeds up to 4000x3000 listed. Preview simulates 26.8 x 39.3 degrees, so
  Preview numbers say little about the device.
- Decoding a ~540x540 region took about 1.7 s on the device (about 10x the
  Mac), and a 3200x2400 still about 1.8 s to capture. Continuous scanning
  stalled the Lens, hence the SCAN button.
- The middle of the camera picture is not the middle of the view; the crop has
  to be projected through the camera's pose (see the Spectacles Crop sample).
  Which camera the still comes from was not settled.

Phase 1 results (Lens Studio Preview on the Mac, so device times will be
slower):

| Test image | Size | Decode | Result |
| --- | --- | --- | --- |
| Clean QR, 8 px modules | 400x400 | 144 ms | read |
| Real Cardputer LCD capture (4 px modules) | 320x170 | 61 ms | read |
| Camera-like, 3 px modules, rotated, noisy | 480x360 | 1,242 ms | read |
| Camera-like, 2 px modules | 480x360 | ~1,300 ms | **missed** |
| Camera-like, 1.5 px modules | 480x360 | 1,288 ms | read |
| No code | - | - | correctly empty |

Decoding is synchronous, so its time is a stall in the Lens; noisy images
cost far more than clean ones. The scanner therefore decodes only a cropped
region (288x292 px of a 720x1080 frame takes about 40 ms in Preview). The
2 px miss is probably aliasing between the 2 px grid and the rotation;
1.5 px read.

Preview's simulated colour camera reports 1008x1512, FOV 26.8x39.3 degrees,
portrait. If the glasses match, a 720 px-wide feed gives about 2.5 px per
Cardputer module at 30 cm, better than the estimate below.

## What it has to do

1. Read frames from the Spectacles colour camera.
2. Find and decode a QR code in them, a few times a second, without dropping
   the Lens frame rate.
3. Tell the user where to look and how close to hold the code.
4. Report the decoded text, plus where the code was in the camera image, once
   it has been read the same way twice in a row.
5. Stop the camera when scanning is done.

Out of scope for v1: other barcode types, Kanji-mode QR payloads, scanning
from the WebView, and multiple codes in one frame.

## Building blocks already available

- **Camera frames.** `CameraModule.requestCamera()` with
  `imageSmallerDimension` gives a live texture; `onNewFrame` fires per frame.
  `ProceduralTextureProvider.createFromTexture()` plus `getPixels()` reads the
  pixels (bottom-left origin). `snap/Viewfinder.ts` in this project already does
  exactly this and logs its timing, so the capture path is proven on device.
- **High-resolution stills.** `CameraModule.requestImage()` returns a
  3200x2400 frame. It is slower, but it is a fallback when the live feed is
  too coarse. Stills only work on the device, not in Lens Studio Preview.
- `createCameraRequest()` must not be called in `onAwake`; start the camera
  from `OnStartEvent` or later.
- **Projection.** `deviceInfoSystem.getTrackingCameraForId(...).project()`
  maps world points to camera pixels; Viewfinder uses it to crop to an on-screen
  frame. SPEQR uses the same trick to crop to its reticle.
- **Decoder.** [jsQR](https://github.com/cozmo/jsQR) (Apache-2.0) is written in
  TypeScript with no browser dependencies: binarizer, finder-pattern locator,
  perspective extractor, Reed-Solomon decoder. The core is about 3,100 lines;
  a 7,000-line Shift-JIS table only matters for Kanji mode and can be stubbed.
  It is vendored as source so Lens Studio compiles it with the rest. ZXing
  (`@zxing/library`, also Apache-2.0) is the fallback if jsQR is too slow or
  misses too much.
- **Permissions.** A Lens with the camera and `InternetModule` is a
  Transparent Permission Lens: the wearer is asked once at launch, or not at
  all with Extended Permissions on. CPXR0_Specs needs the internet anyway, for
  the WebSocket.
- **No existing QR scanner.** Snap's docs list no QR or barcode sample or
  package for Spectacles; the closest helpers are Marker Tracking (fixed
  images, not codes) and Crop Camera Texture in the Asset Library.

## The main risk: pixels per module

The Cardputer QR is about 17 mm across for 33 modules, so each module is about
0.5 mm. These are estimates to replace with measurements:

| Camera source | Approx. camera px per module at 30 cm | Decodable? |
| --- | --- | --- |
| Live feed, smaller side 480 | ~1.2 | No; jsQR needs about 3 |
| Live feed, smaller side 1080 (if supported) | ~2.5 | Marginal |
| Live feed 480, held at 15 cm | ~2.4 | Marginal |
| Still image 3200x2400 | ~7 | Yes, but slow |

So the plan does not assume the live feed works at arm's length. Two
mitigations are built in from the start:

- **Crop, then scan at full resolution.** Request the largest live resolution
  the device lists (`getSupportedImageResolutions()`), but read and decode only
  the region under the reticle. That keeps `getPixels` and decode cost small.
- **Still-image fallback.** If the live feed has not decoded after about 3 s
  while a code-like pattern is visible, take one `requestImage()` still and
  decode the cropped region of that.

Making the QR bigger on the device is also possible. `cp0xr` already uses the
largest module size that fits; a shorter tunnel hostname would allow 5 px modules.

## Library shape

```
Assets/SPEQR/
  SpeqrScanner.ts       component: camera, cropping, throttling, events
  SpeqrReticle.ts       optional component: viewfinder frame and status text
  luma.ts               RGBA -> 8-bit luminance, cropped and optionally downscaled
  decode/               vendored jsQR source (Apache-2.0, LICENSE kept)
  test/SpeqrSelfTest.ts decodes bundled QR textures in the editor, no camera
  test/qr-*.png         test images, including a capture of the Cardputer LCD
  README.md
```

`SpeqrScanner` inputs (all tunable in the Inspector):

| Input | Default | Meaning |
| --- | --- | --- |
| `cameraResolution` | largest supported | `imageSmallerDimension` for the live feed |
| `roi` | reticle | crop region: the reticle, or a centred fraction of the frame |
| `scansPerSecond` | 4 | decode attempts per second |
| `confirmations` | 2 | identical reads needed before `onResult` |
| `accept` | any | regex the text must match, otherwise ignored |
| `stillFallbackSeconds` | 3 | 0 turns the still-image fallback off |
| `autoStop` | true | stop the camera after a result |

API:

```ts
scanner.start(): void
scanner.stop(): void
scanner.onResult.add((r: { text: string; corners: vec2[]; source: "live" | "still"; ms: number }) => ...)
scanner.onStatus.add((s: { state: "searching" | "found" | "decoding" | "still" | "done"; hint: string }) => ...)
```

`SpeqrReticle` follows the best-practices doc: a head-locked frame at about
45 cm while scanning (short-lived, so head-locked is right), step text such as
`LOOK AT THE CODE` or `CLOSER`, a clear confirmation flash, then it removes
itself. It is optional, so a Lens can draw its own.

## How CPXR0_Specs uses it

1. Scan with `accept: ^https://[a-z0-9-]+\.trycloudflare\.com/\?t=[0-9a-f]+$`.
2. Turn `https://host/?t=TOKEN` into `wss://host/ws?t=TOKEN`.
3. Open it with `InternetModule.createWebSocket()`. Binary frames arrive as a
   `Blob` (`await data.bytes()`; `binaryType = "arraybuffer"` is not
   supported), text frames as strings, matching what `cp0xr` sends. Per Snap's
   docs, any `wss` host works and needs no Experimental API, so a Lens built
   this way can be published. In Lens Studio Preview the WebSocket only works
   with Device Type Override set to Spectacles.

Rendering the terminal in the Lens is the next project. The likely approach is
for `cp0xr` to run its own terminal emulator (a Go VT library) and send the
Lens a ready-made screen grid, so the Lens needs no escape-sequence parser. The
WebView package already in the project can show the existing WebXR page as an
interim fallback.

## Phases and validation gates

1. **Decoder in the editor (no camera).** Vendor jsQR, build `luma.ts`, and
   decode the bundled test images in Lens Studio Preview.
   Gate: all test images decode; time per decode is logged.
2. **Camera on device.** Log supported resolutions and live-feed capture cost,
   then decode a large QR shown on a laptop screen.
   Gate: decodes within 1 s at 50 cm; Lens stays smooth while scanning.
3. **Cardputer LCD.** Scan the real `cp0xr` QR at 20, 30 and 40 cm, live and
   via the still fallback.
   Gate: a reliable read at 30 cm by some path. If not, revisit the QR size on
   the device.
4. **Reticle UX.** Status text, distance hints, confirmation, auto-stop.
   Gate: a first-time wearer scans without instructions.
5. **Package.** Export `Assets/SPEQR` as a Lens Studio package with README and
   licence, then import it into a clean project.
   Gate: the self-test passes in the clean project.
6. **CPXR0_Specs connects.** Scan, open the WebSocket, show `LINK UP` and raw
   output in a text panel.
   Gate: the same session is visible on the Cardputer and in the Lens.

Phases 2, 3 and 6 need the Spectacles and their camera; phases 1, 4 and 5 can
largely be done in the editor.

## Open questions

- Which live resolutions the Spectacles colour camera supports, and what
  `getPixels` on a cropped region costs at the largest one. Snap's docs do not
  list them; the device returns the closest supported size, so phase 2 logs
  `getSupportedImageResolutions()`.
- Whether jsQR's decode time on Spectacles allows 4 scans a second; if not,
  downscale, lower the rate, or switch to ZXing.
- CPXR0_Specs started as a copy of NFCTapInXR (`lensName: NFCTapInXR`, BLE,
  maplet and SVG scripts). Whether to strip that before SPEQR goes in.
