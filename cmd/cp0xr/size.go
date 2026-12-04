package main

// Remote sizing. A viewer with more room than the Cardputer's 45x10 LCD (the
// glasses) may ask for a bigger terminal:
//
//	POST /size?t=<token>&cols=N&rows=M     make the shell's terminal N x M
//	POST /size?t=<token>&cols=0            give the size back to the LCD
//
// While a remote size is in force the shell's output no longer fits the local
// screen, so instead of passing it through, cp0xr draws a window of the
// emulated screen that follows the cursor. The size is given back when the
// last /grid viewer has been gone for a few seconds.

import (
	"bytes"
	"crypto/subtle"
	"fmt"
	"net/http"
	"os"
	"strconv"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/creack/pty"
)

const (
	minRemoteCols, maxRemoteCols = 20, 200
	minRemoteRows, maxRemoteRows = 5, 60
	viewportInterval             = 100 * time.Millisecond
	remoteGrace                  = 8 * time.Second
)

type sizer struct {
	mu          sync.Mutex // also serialises writes to the local screen
	local       pty.Winsize
	remote      *pty.Winsize
	viewers     int
	top, left   int    // window into the big screen shown locally
	drawn       uint64 // grid version last drawn locally
	interactive bool   // the local screen is a terminal we may draw on
}

// localOut passes shell output to the local screen, unless a remote size is
// in force (then viewportLoop draws instead).
func (s *server) localOut(p []byte) {
	s.size.mu.Lock()
	defer s.size.mu.Unlock()
	if s.size.remote == nil {
		_, _ = os.Stdout.Write(p)
	}
}

// localResized records the local terminal's size and applies it if it rules.
func (s *server) localResized(ws pty.Winsize) {
	s.size.mu.Lock()
	defer s.size.mu.Unlock()
	s.size.local = ws
	if s.size.remote == nil {
		s.applyLocked(ws)
	} else {
		s.size.drawn = 0 // redraw the window at the new local size
	}
}

func (s *server) applyLocked(ws pty.Winsize) {
	if s.ptmx != nil {
		_ = pty.Setsize(s.ptmx, &ws)
	}
	s.hub.resize(int(ws.Cols), int(ws.Rows))
}

// setRemote puts a remote size in force, or with cols == 0 gives it back.
func (s *server) setRemote(cols, rows int) {
	s.size.mu.Lock()
	defer s.size.mu.Unlock()
	if cols == 0 {
		if s.size.remote == nil {
			return
		}
		s.size.remote = nil
		if s.size.interactive {
			_, _ = os.Stdout.WriteString("\x1b[0m\x1b[2J\x1b[H\x1b[?25h")
		}
		s.applyLocked(s.size.local) // the shell redraws for the local size
		return
	}
	ws := pty.Winsize{Cols: uint16(cols), Rows: uint16(rows)}
	if s.size.remote != nil && *s.size.remote == ws {
		return
	}
	s.size.remote = &ws
	s.size.drawn = 0
	s.applyLocked(ws)
}

// viewerJoined and viewerLeft count /grid viewers; the remote size is given
// back once none has been connected for remoteGrace.
func (s *server) viewerJoined() {
	s.size.mu.Lock()
	s.size.viewers++
	s.size.mu.Unlock()
}

func (s *server) viewerLeft() {
	s.size.mu.Lock()
	s.size.viewers--
	s.size.mu.Unlock()
	time.AfterFunc(remoteGrace, func() {
		s.size.mu.Lock()
		gone := s.size.viewers == 0
		s.size.mu.Unlock()
		if gone {
			s.setRemote(0, 0)
		}
	})
}

func (s *server) handleSize(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	if subtle.ConstantTimeCompare([]byte(q.Get("t")), []byte(s.token)) != 1 {
		http.Error(w, "bad token", http.StatusForbidden)
		return
	}
	if r.Method != http.MethodPost {
		http.Error(w, "POST only", http.StatusMethodNotAllowed)
		return
	}
	cols, err1 := strconv.Atoi(q.Get("cols"))
	rows, _ := strconv.Atoi(q.Get("rows"))
	switch {
	case err1 != nil:
		http.Error(w, "cols and rows must be numbers", http.StatusBadRequest)
		return
	case cols == 0:
		s.setRemote(0, 0)
	case cols < minRemoteCols || cols > maxRemoteCols || rows < minRemoteRows || rows > maxRemoteRows:
		http.Error(w, fmt.Sprintf("size must be %d-%d columns by %d-%d rows", minRemoteCols, maxRemoteCols, minRemoteRows, maxRemoteRows), http.StatusBadRequest)
		return
	default:
		s.setRemote(cols, rows)
	}
	w.WriteHeader(http.StatusNoContent)
}

// viewportLoop draws the cursor's neighbourhood of the big screen on the
// local one while a remote size is in force.
func (s *server) viewportLoop() {
	for range time.Tick(viewportInterval) {
		s.size.mu.Lock()
		if s.size.remote != nil && s.size.interactive {
			snap := s.grid.snapshot()
			if snap.version != s.size.drawn {
				s.size.drawn = snap.version
				_, _ = os.Stdout.Write(s.size.viewport(snap))
			}
		}
		s.size.mu.Unlock()
	}
}

// viewport renders a local-sized window of snap as escape sequences. It moves
// down only as far as needed to keep the cursor in it, and sideways only
// while the cursor is past the local width. Colours are kept
// to the basic eight: the launcher's terminal is a plain vt100.
func (z *sizer) viewport(snap gridSnapshot) []byte {
	lc, lr := min(int(z.local.Cols), snap.cols), min(int(z.local.Rows), snap.rows)
	if lc <= 0 || lr <= 0 {
		return nil
	}
	z.top = scrollTo(z.top, snap.cy, lr, snap.rows)
	if snap.cx < lc {
		// Home whenever the cursor allows it. Following sideways only as far
		// as needed would leave the window off to the right after a full
		// screen program parks the cursor there, hiding the prompt.
		z.left = 0
	} else {
		z.left = scrollTo(z.left, snap.cx, lc, snap.cols)
	}
	var b bytes.Buffer
	b.WriteString("\x1b[?25l")
	var enc [utf8.UTFMax]byte
	for r := 0; r < lr; r++ {
		fmt.Fprintf(&b, "\x1b[%d;1H\x1b[0m", r+1)
		row := snap.cells[z.top+r]
		last := ""
		n := lc
		if r == lr-1 && lc == int(z.local.Cols) {
			n-- // writing the bottom-right cell can scroll some terminals
		}
		for c := 0; c < n; c++ {
			o := (z.left + c) * 5
			ch := rune(row[o]) | rune(row[o+1])<<8
			if sgr := sgrFor(row[o+2], row[o+3], row[o+4]); sgr != last {
				b.WriteString(sgr)
				last = sgr
			}
			if ch < 32 {
				ch = ' '
			}
			b.Write(enc[:utf8.EncodeRune(enc[:], ch)])
		}
	}
	fmt.Fprintf(&b, "\x1b[0m\x1b[%d;%dH", snap.cy-z.top+1, min(snap.cx-z.left, lc-1)+1)
	if snap.cursor {
		b.WriteString("\x1b[?25h")
	}
	return b.Bytes()
}

// scrollTo returns the window start nearest to start that shows pos, for a
// window of size view over total cells.
func scrollTo(start, pos, view, total int) int {
	if pos < start {
		start = pos
	}
	if pos >= start+view {
		start = pos - view + 1
	}
	return max(0, min(start, total-view))
}

func sgrFor(fg, bg, attr byte) string {
	s := "\x1b[0"
	if attr&4 != 0 {
		s += ";1"
	}
	if attr&2 != 0 {
		s += ";4"
	}
	if attr&1 != 0 {
		s += ";7"
	}
	if attr&32 == 0 && fg < 16 {
		s += ";" + strconv.Itoa(30+int(fg%8))
	}
	if attr&64 == 0 && bg < 16 {
		s += ";" + strconv.Itoa(40+int(bg%8))
	}
	return s + "m"
}
