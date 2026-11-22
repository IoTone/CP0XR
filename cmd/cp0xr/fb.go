package main

import (
	"errors"
	"fmt"
	"os"
	"strconv"
	"strings"

	"github.com/skip2/go-qrcode"
)

// quietModules is the white border around the QR. The spec asks for 4, but
// the whole LCD is filled white, and 2 leaves room for larger modules.
const quietModules = 2

type framebuffer struct {
	path                  string
	width, height, stride int
	bpp                   int
}

// findFramebuffer locates the Cardputer Zero LCD. It is the fb_st7789v entry
// in /proc/fb, usually /dev/fb1; /dev/fb0 may be HDMI. For testing, CP0XR_FB
// names a device or plain file and CP0XR_FB_GEOM gives WIDTHxHEIGHTxBPP.
func findFramebuffer() (*framebuffer, error) {
	if p := os.Getenv("CP0XR_FB"); p != "" {
		fb := &framebuffer{path: p, width: 320, height: 170, bpp: 16}
		if g := os.Getenv("CP0XR_FB_GEOM"); g != "" {
			if _, err := fmt.Sscanf(g, "%dx%dx%d", &fb.width, &fb.height, &fb.bpp); err != nil {
				return nil, fmt.Errorf("CP0XR_FB_GEOM %q: want WIDTHxHEIGHTxBPP", g)
			}
		}
		fb.stride = fb.width * fb.bpp / 8
		return fb, nil
	}
	// Prefer the driver name, then fall back to the LCD's geometry: the fb
	// number and driver name differ between OS images (fb0 or fb1).
	var fallback *framebuffer
	for num := 0; num < 4; num++ {
		sys := fmt.Sprintf("/sys/class/graphics/fb%d/", num)
		size, err := os.ReadFile(sys + "virtual_size")
		if err != nil {
			continue
		}
		fb := &framebuffer{path: fmt.Sprintf("/dev/fb%d", num)}
		if _, err := fmt.Sscanf(strings.TrimSpace(string(size)), "%d,%d", &fb.width, &fb.height); err != nil {
			continue
		}
		if fb.bpp, err = readInt(sys + "bits_per_pixel"); err != nil {
			continue
		}
		if fb.stride, err = readInt(sys + "stride"); err != nil {
			fb.stride = fb.width * fb.bpp / 8
		}
		name, _ := os.ReadFile(sys + "name")
		if strings.Contains(string(name), "st7789") {
			return fb, nil
		}
		if fallback == nil && fb.width == 320 && fb.height == 170 {
			fallback = fb
		}
	}
	if fallback != nil {
		return fallback, nil
	}
	return nil, errors.New("no Cardputer LCD framebuffer found")
}

func readInt(path string) (int, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return 0, err
	}
	return strconv.Atoi(strings.TrimSpace(string(b)))
}

// drawQR paints the QR for url, centred on white, into the w x h pixel region
// at (x, y), using the largest whole-pixel module size that fits. It returns
// that module size. Only the region is written, so the launcher's top bar and
// the rest of its terminal are left alone.
func (fb *framebuffer) drawQR(url string, x, y, w, h int) (int, error) {
	if fb.bpp != 16 && fb.bpp != 32 {
		return 0, fmt.Errorf("unsupported framebuffer depth %d", fb.bpp)
	}
	w, h = min(w, fb.width-x), min(h, fb.height-y)
	q, err := qrcode.New(url, qrcode.Low)
	if err != nil {
		return 0, err
	}
	q.DisableBorder = true
	bits := q.Bitmap()
	n := len(bits)
	scale := min(w, h) / (n + 2*quietModules)
	if scale < 2 {
		return 0, fmt.Errorf("QR of %d modules does not fit %dx%d px", n, w, h)
	}
	x0, y0 := (w-n*scale)/2, (h-n*scale)/2

	f, err := os.OpenFile(fb.path, os.O_WRONLY, 0)
	if err != nil {
		return 0, err
	}
	defer f.Close()
	bytesPP := fb.bpp / 8
	row := make([]byte, w*bytesPP)
	for py := 0; py < h; py++ {
		for px := 0; px < w; px++ {
			qx, qy := (px-x0)/scale, (py-y0)/scale
			dark := px >= x0 && py >= y0 && qx < n && qy < n && bits[qy][qx]
			v := byte(0xff) // all-ones is white, zero is black, in RGB565 and XRGB8888
			if dark {
				v = 0
			}
			for i := 0; i < bytesPP; i++ {
				row[px*bytesPP+i] = v
			}
		}
		if _, err := f.WriteAt(row, int64((y+py)*fb.stride+x*bytesPP)); err != nil {
			return 0, err
		}
	}
	return scale, nil
}
