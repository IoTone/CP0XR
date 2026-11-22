# Application Store Publish Record

Keep this file in the application project root. Update it when package
metadata, listing copy, assets, privacy choices, or submission status changes.

Portal: <https://dev.cardputer.cc/#/upload>

## Package

- Debian package path: `dist/cp0xr_0.1.0_arm64.deb` (build with `make package`)
- Package: `cp0xr`
- Version: `0.1.0`
- Architecture: `arm64`
- Maintainer: `IoTone` (TODO: add a contact email before publishing)
- APPLaunch desktop path: `/usr/share/APPLaunch/applications/cp0xr.desktop`
- Executable path: `/usr/share/APPLaunch/bin/cp0xr`

## Source and Ownership

- Public source repository: TODO (expected `https://github.com/IoTone/CP0XR`; not pushed yet)
- Expected GitHub uploader/owner: TODO
- Hide uploader email: `true`

## Listing

- Application name: CP0XR
- One-line summary (maximum 80 characters): Mirror this terminal into mixed reality: scan the QR with an XR browser
- Description: TODO
- Categories (maximum 6): TODO

## Assets

- 256 x 256 source icon: `packaging/cp0xr.png` (terminal wearing AR glasses; regenerate with `go run ./tools/icon packaging/cp0xr.png`)
- Icon packaged in `.deb`: `share/images/cp0xr.png`
- Screenshot 1 (320 x 170): TODO
- Screenshot 2 (320 x 170): TODO
- Screenshot 3 (320 x 170): TODO
- Screenshot 4 (320 x 170): TODO
- Optional screenshot 5 (portal supports up to 6): TODO
- Optional screenshot 6 (portal supports up to 6): TODO

## Preflight

- [x] `.deb` exists and can be parsed.
- [ ] Control fields contain Package, Version, Architecture, and Maintainer.
- [x] Architecture is appropriate for the package (`arm64` for native binaries).
- [x] APPLaunch `.desktop`, executable, and PNG icon exist inside the package.
- [ ] Package name ownership and update version are valid.
- [ ] Listing copy and categories have been reviewed.
- [ ] Four clean 320 x 170 baseline screenshots exist.
- [ ] No credentials, tokens, or private server details are embedded.
- [ ] The user explicitly approved external submission.

## Submission Result

- Status: `not submitted`
- Submitted at: TODO
- Portal message: TODO
- Actions URL: TODO
- Tracking or pull-request URL: TODO

## Notes

- The app needs `cloudflared` (linux-arm64) on `PATH` or in `~/.local/bin`; it is not bundled.
- Not yet launched from APPLaunch: registration, the QR overlay in the launcher terminal, and
  return-to-launcher are untested.
