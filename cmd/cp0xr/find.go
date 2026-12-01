package main

// POST /find?t=<token>: helps the wearer locate the Cardputer. It blinks the
// LCD magenta for ten seconds and opens another BLE advertising window, so a
// native client can show how close it is from the signal strength.

import (
	"crypto/subtle"
	"net/http"
	"os"
	"sync/atomic"
	"time"
)

const (
	findBlinks = 10
	findOn     = 300 * time.Millisecond
	findOff    = 700 * time.Millisecond
)

var finding atomic.Bool

func (s *server) handleFind(w http.ResponseWriter, r *http.Request) {
	got := r.URL.Query().Get("t")
	if subtle.ConstantTimeCompare([]byte(got), []byte(s.token)) != 1 {
		http.Error(w, "bad token", http.StatusForbidden)
		return
	}
	if r.Method != http.MethodPost {
		http.Error(w, "POST only", http.StatusMethodNotAllowed)
		return
	}
	if s.onFind != nil {
		s.onFind()
	}
	if !finding.CompareAndSwap(false, true) {
		w.WriteHeader(http.StatusAccepted) // already blinking
		return
	}
	fb, err := findFramebuffer()
	if err != nil {
		finding.Store(false)
		http.Error(w, err.Error(), http.StatusServiceUnavailable)
		return
	}
	go func() {
		defer finding.Store(false)
		for i := 0; i < findBlinks; i++ {
			if err := fb.blink(findOn); err != nil {
				return
			}
			time.Sleep(findOff)
		}
	}()
	w.WriteHeader(http.StatusAccepted)
}

// blink fills the LCD with magenta for d, then puts back what was there. The
// picture is saved just before each blink, so anything the terminal draws
// between blinks is kept.
func (fb *framebuffer) blink(d time.Duration) error {
	f, err := os.OpenFile(fb.path, os.O_RDWR, 0)
	if err != nil {
		return err
	}
	defer f.Close()
	saved := make([]byte, fb.stride*fb.height)
	if _, err := f.ReadAt(saved, 0); err != nil {
		return err
	}
	fill := make([]byte, len(saved))
	bytesPP := fb.bpp / 8
	for y := 0; y < fb.height; y++ {
		for x := 0; x < fb.width; x++ {
			o := y*fb.stride + x*bytesPP
			if bytesPP == 2 { // RGB565 magenta, little endian
				fill[o], fill[o+1] = 0x1f, 0xf8
			} else if bytesPP == 4 { // XRGB8888
				fill[o], fill[o+1], fill[o+2], fill[o+3] = 0xff, 0x00, 0xff, 0xff
			}
		}
	}
	if _, err := f.WriteAt(fill, 0); err != nil {
		return err
	}
	time.Sleep(d)
	_, err = f.WriteAt(saved, 0)
	return err
}
