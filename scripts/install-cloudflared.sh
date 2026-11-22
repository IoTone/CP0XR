#!/bin/sh
# Install or update cloudflared for the current user, without root.
#
# Run it on the Cardputer Zero, or from your computer over SSH:
#   ssh pi@czero.local 'sh -s' < scripts/install-cloudflared.sh
#
# It downloads the latest official release from Cloudflare's GitHub into
# ~/.local/bin/cloudflared (override with CLOUDFLARED_DIR), where cp0xr looks
# for it. The old binary is only replaced once the new one has run.
set -eu

dir=${CLOUDFLARED_DIR:-"$HOME/.local/bin"}

case $(uname -m) in
  aarch64 | arm64) arch=arm64 ;;
  armv7* | armv6*) arch=arm ;;
  x86_64 | amd64) arch=amd64 ;;
  *) echo "install-cloudflared: unsupported CPU $(uname -m)" >&2; exit 1 ;;
esac
[ "$(uname -s)" = Linux ] || { echo "install-cloudflared: this script is for Linux (on macOS: brew install cloudflared)" >&2; exit 1; }

if command -v curl >/dev/null 2>&1; then
  fetch() { curl -fsSL --retry 3 -o "$1" "$2"; }
elif command -v wget >/dev/null 2>&1; then
  fetch() { wget -q -O "$1" "$2"; }
else
  echo "install-cloudflared: needs curl or wget" >&2; exit 1
fi

url="https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-$arch"
mkdir -p "$dir"
tmp="$dir/.cloudflared.$$"
trap 'rm -f "$tmp"' EXIT INT TERM

echo "install-cloudflared: downloading $url"
fetch "$tmp" "$url"
chmod 755 "$tmp"
if ! version=$("$tmp" --version 2>&1); then
  echo "install-cloudflared: the download does not run: $version" >&2; exit 1
fi
mv -f "$tmp" "$dir/cloudflared"
trap - EXIT INT TERM

echo "install-cloudflared: installed $dir/cloudflared"
echo "install-cloudflared: $version"
case ":$PATH:" in
  *":$dir:"*) ;;
  *) echo "install-cloudflared: note: $dir is not on PATH; cp0xr finds it there anyway" ;;
esac
