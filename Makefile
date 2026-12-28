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

# Android XR app for the Xreal Aura (android-xr/). The script picks a JDK
# 17-21, which Gradle for Android XR needs.
.PHONY: android android-test android-run
android:
	scripts/android-build build
android-test:
	scripts/android-build test
android-run:
	scripts/android-build run

# APPLaunch package. Stages on this machine, then builds the .deb on the device
# (DEVICE is an ssh target) because dpkg-deb is not available on macOS.
# The default DEVICE is only a placeholder: pass your own, for example
# `make package DEVICE=pi@czero.local`, or export DEVICE in your shell.
SKILL := .claude/skills/cardputer-zero-application
VERSION ?= 0.4.1
DEVICE ?= pi@192.168.1.X
DESKTOP := dist/debian-cp0xr/usr/share/APPLaunch/applications/cp0xr.desktop

# Stop before anything is built or removed if DEVICE is not a real target.
.PHONY: check-device
check-device:
	@case '$(DEVICE)' in \
		''|*.X|*' '*) echo "error: DEVICE is not set (got '$(DEVICE)'). Use: make $(MAKECMDGOALS) DEVICE=user@host" >&2; exit 1 ;; \
	esac

.PHONY: package
package: check-device device
	rm -rf dist && mkdir -p dist/stage-bin
	cp bin/cp0xr-linux-arm64 dist/stage-bin/cp0xr
	python3 $(SKILL)/scripts/make_applauncher_package.py --app-name CP0XR --package cp0xr \
		--version $(VERSION) --binary dist/stage-bin/cp0xr --icon packaging/cp0xr.png --terminal \
		--maintainer "IoTone" --homepage https://github.com/IoTone/CP0XR \
		--description "Mirror this terminal into mixed reality: scan the QR with an XR browser" \
		--out dist
	# The launcher entry starts the tunnel, the QR and a BLE window in one click;
	# -lan falls back to the Wi-Fi address when Cloudflare refuses a tunnel.
	perl -pi -e 's|^(Exec=\S*/cp0xr)$$|$$1 -ble -lan|' $(DESKTOP)
	grep -q -- '^Exec=.*/cp0xr -ble -lan$$' $(DESKTOP)
	COPYFILE_DISABLE=1 tar -C dist -czf dist/stage.tgz debian-cp0xr
	ssh $(DEVICE) 'rm -rf /tmp/cp0xr-pkg && mkdir -p /tmp/cp0xr-pkg'
	scp -q dist/stage.tgz $(DEVICE):/tmp/cp0xr-pkg/
	ssh $(DEVICE) 'cd /tmp/cp0xr-pkg && tar xzf stage.tgz && dpkg-deb --root-owner-group -b debian-cp0xr cp0xr_$(VERSION)_arm64.deb'
	scp -q $(DEVICE):/tmp/cp0xr-pkg/cp0xr_$(VERSION)_arm64.deb dist/
	@echo "built dist/cp0xr_$(VERSION)_arm64.deb (also at /tmp/cp0xr-pkg on the device)"

# HDMI Console: a launcher app that hands the built-in keyboard to the HDMI
# console until reboot (packaging/hdmi-console/hdmi-console). Built in
# build/hdmi-console so `make package` (which clears dist/) leaves it alone.
HDMI_VERSION ?= 0.1.1
HDMI_OUT := build/hdmi-console

.PHONY: package-hdmi
package-hdmi: check-device
	rm -rf $(HDMI_OUT) && mkdir -p $(HDMI_OUT)
	python3 $(SKILL)/scripts/make_applauncher_package.py --app-name "HDMI Console" --package hdmi-console \
		--version $(HDMI_VERSION) --binary packaging/hdmi-console/hdmi-console \
		--icon packaging/hdmi-console/hdmi-console.png --terminal \
		--maintainer "IoTone" --homepage https://github.com/IoTone/CP0XR \
		--description "Use the built-in keyboard on an HDMI screen until reboot (hdmi-console off to undo)" \
		--out $(HDMI_OUT)
	install -d $(HDMI_OUT)/debian-hdmi-console/usr/bin
	install -m 0755 packaging/hdmi-console/hdmi-console $(HDMI_OUT)/debian-hdmi-console/usr/bin/hdmi-console
	COPYFILE_DISABLE=1 tar -C $(HDMI_OUT) -czf $(HDMI_OUT)/stage.tgz debian-hdmi-console
	ssh $(DEVICE) 'rm -rf /tmp/hdmi-console-pkg && mkdir -p /tmp/hdmi-console-pkg'
	scp -q $(HDMI_OUT)/stage.tgz $(DEVICE):/tmp/hdmi-console-pkg/
	ssh $(DEVICE) 'cd /tmp/hdmi-console-pkg && tar xzf stage.tgz && dpkg-deb --root-owner-group -b debian-hdmi-console hdmi-console_$(HDMI_VERSION)_arm64.deb'
	scp -q $(DEVICE):/tmp/hdmi-console-pkg/hdmi-console_$(HDMI_VERSION)_arm64.deb $(HDMI_OUT)/
	@echo "built $(HDMI_OUT)/hdmi-console_$(HDMI_VERSION)_arm64.deb (also at /tmp/hdmi-console-pkg on the device)"
