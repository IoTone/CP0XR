// SPEQR: jsQR's full Shift-JIS table (about 7,000 lines) is left out to keep
// the Lens small, so Kanji-mode QR segments decode as "?". Byte, numeric and
// alphanumeric modes, which URLs use, are unaffected. Modified from jsQR.
export const shiftJISTable: {[key: number]: number} = {};
