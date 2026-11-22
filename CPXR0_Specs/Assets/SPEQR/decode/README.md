# decode/ — vendored jsQR

Source of [jsQR](https://github.com/cozmo/jsQR) by Cosmo Wolfe, Apache License
2.0 (see `LICENSE.txt`), copied from the `master` branch without its tests.

SPEQR changes, each marked `SPEQR:` in the code:

- `decoder/decodeData/shiftJISTable.ts` is an empty stub, so Kanji-mode
  segments decode as `?`. URLs never use Kanji mode.
- `index.ts` merges options into a fresh object; upstream mutated its shared
  defaults between calls.
- Imports of folders (`./binarizer`) are written out as `./binarizer/index`,
  because Lens Studio's module loader does not resolve folder imports.
