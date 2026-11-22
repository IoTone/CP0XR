RESONANCE ?= ../aframe-resonance-audio-component

.PHONY: build device run vendor

build:
	go build -o bin/cp0xr ./cmd/cp0xr

# Static arm64 binary for the Cardputer Zero.
device:
	GOOS=linux GOARCH=arm64 CGO_ENABLED=0 go build -o bin/cp0xr-linux-arm64 ./cmd/cp0xr

# Serve the frontend from disk so edits show up on reload.
run: build
	./bin/cp0xr -web web

# Refresh the vendored A-Frame and Resonance builds from the sibling repo
# (run `npm run build` there first).
vendor:
	cp $(RESONANCE)/node_modules/aframe/dist/aframe-v1.8.0.min.js web/vendor/
	cp $(RESONANCE)/dist/aframe-resonance-audio-component.min.js web/vendor/

# APPLaunch package. Stages on this machine, then builds the .deb on the device
# (DEVICE is an ssh target) because dpkg-deb is not available on macOS.
SKILL := .claude/skills/cardputer-zero-application
VERSION ?= 0.2.0
DEVICE ?= pi@192.168.1.X

.PHONY: package
package: device
	rm -rf dist && mkdir -p dist/stage-bin
	cp bin/cp0xr-linux-arm64 dist/stage-bin/cp0xr
	python3 $(SKILL)/scripts/make_applauncher_package.py --app-name CP0XR --package cp0xr \
		--version $(VERSION) --binary dist/stage-bin/cp0xr --icon packaging/cp0xr.png --terminal \
		--maintainer "IoTone" --homepage https://github.com/IoTone/CP0XR \
		--description "Mirror this terminal into mixed reality: scan the QR with an XR browser" \
		--out dist
	COPYFILE_DISABLE=1 tar -C dist -czf dist/stage.tgz debian-cp0xr
	ssh $(DEVICE) 'rm -rf /tmp/cp0xr-pkg && mkdir -p /tmp/cp0xr-pkg'
	scp -q dist/stage.tgz $(DEVICE):/tmp/cp0xr-pkg/
	ssh $(DEVICE) 'cd /tmp/cp0xr-pkg && tar xzf stage.tgz && dpkg-deb --root-owner-group -b debian-cp0xr cp0xr_$(VERSION)_arm64.deb'
	scp -q $(DEVICE):/tmp/cp0xr-pkg/cp0xr_$(VERSION)_arm64.deb dist/
	@echo "built dist/cp0xr_$(VERSION)_arm64.deb (also at /tmp/cp0xr-pkg on the device)"
