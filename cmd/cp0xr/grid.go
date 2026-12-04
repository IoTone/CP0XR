package main

// The /grid stream: a server-side terminal emulator (vt10x) keeps the screen,
// and clients receive only the rows that changed, as ready-to-draw cells.
// Clients that cannot parse escape sequences cheaply, such as the Spectacles
// Lens, use this instead of the raw /ws byte stream.
//
// Frame (binary, little endian):
//
//	u8  'G'
//	u8  version (1)
//	u16 cols, u16 rows
//	u16 cursor x, u16 cursor y
//	u8  flags: bit0 cursor visible, bit1 the bell rang since the last frame
//	u16 number of rows that follow
//	per row: u16 row index, then cols cells of 5 bytes:
//	  u16 character (BMP; anything above is sent as '?'), u8 fg, u8 bg, u8 attr
//
// attr bits: 1 reverse, 2 underline, 4 bold, 8 italic, 16 blink,
// 32 default fg (fg byte unused), 64 default bg (bg byte unused).
// Colours are xterm-256 indices; 24-bit colours are mapped to the nearest.

import (
	"context"
	"crypto/subtle"
	"encoding/binary"
	"hash/fnv"
	"log"
	"net/http"
	"sync"
	"time"

	"github.com/coder/websocket"
	"github.com/hinshun/vt10x"
)

const gridInterval = 50 * time.Millisecond // at most 20 updates a second

// vt10x keeps its attribute bits unexported; these are their values.
const (
	vtReverse   = 1 << 0
	vtUnderline = 1 << 1
	vtBold      = 1 << 2
	vtItalic    = 1 << 4
	vtBlink     = 1 << 5
)

type grid struct {
	mu      sync.Mutex
	term    vt10x.Terminal
	version uint64 // bumped on every change; clients compare against it
	bells   uint64 // BEL bytes seen outside OSC sequences
	osc     int    // 0 text, 1 after ESC, 2 inside an OSC (which a BEL may end)
}

func newGrid(cols, rows int) *grid {
	return &grid{term: vt10x.New(vt10x.WithSize(cols, rows))}
}

func (g *grid) write(p []byte) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.feed(p)
	g.countBells(p)
	g.version++
}

// feed gives p to the emulator. The emulator is a mirror for viewers; a fault
// in it on some odd escape sequence must not end the shell session.
func (g *grid) feed(p []byte) {
	defer func() {
		if r := recover(); r != nil {
			log.Printf("grid: emulator fault on %d bytes: %v", len(p), r)
		}
	}()
	_, _ = g.term.Write(p)
}

// countBells counts terminal bells. A BEL that ends an OSC sequence (such as
// the window title a shell prompt sets) is not a bell.
func (g *grid) countBells(p []byte) {
	for _, c := range p {
		switch g.osc {
		case 0:
			if c == 0x07 {
				g.bells++
			} else if c == 0x1b {
				g.osc = 1
			}
		case 1:
			if c == ']' {
				g.osc = 2
			} else if c != 0x1b {
				g.osc = 0
			}
		case 2:
			if c == 0x07 {
				g.osc = 0
			} else if c == 0x1b {
				g.osc = 1 // ESC \ ends the sequence
			}
		}
	}
}

func (g *grid) resize(cols, rows int) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.term.Resize(cols, rows)
	g.version++
}

type gridSnapshot struct {
	cols, rows int
	cx, cy     int
	cursor     bool
	cells      [][]byte // per row, cols*5 bytes
	hashes     []uint64
	version    uint64
	bells      uint64
}

func (g *grid) snapshot() gridSnapshot {
	g.mu.Lock()
	defer g.mu.Unlock()
	t := g.term
	t.Lock()
	defer t.Unlock()
	cols, rows := t.Size()
	cur := t.Cursor()
	s := gridSnapshot{
		cols: cols, rows: rows, cx: cur.X, cy: cur.Y,
		cursor: t.CursorVisible(), version: g.version, bells: g.bells,
		cells: make([][]byte, rows), hashes: make([]uint64, rows),
	}
	for y := 0; y < rows; y++ {
		row := make([]byte, cols*5)
		for x := 0; x < cols; x++ {
			c := t.Cell(x, y)
			ch := c.Char
			if ch == 0 {
				ch = ' '
			} else if ch > 0xFFFF {
				ch = '?'
			}
			var attr byte
			m := int(c.Mode)
			if m&vtReverse != 0 {
				attr |= 1
			}
			if m&vtUnderline != 0 {
				attr |= 2
			}
			if m&vtBold != 0 {
				attr |= 4
			}
			if m&vtItalic != 0 {
				attr |= 8
			}
			if m&vtBlink != 0 {
				attr |= 16
			}
			fg, fgDefault := colorIndex(c.FG)
			bg, bgDefault := colorIndex(c.BG)
			if fgDefault {
				attr |= 32
			}
			if bgDefault {
				attr |= 64
			}
			o := x * 5
			binary.LittleEndian.PutUint16(row[o:], uint16(ch))
			row[o+2], row[o+3], row[o+4] = fg, bg, attr
		}
		h := fnv.New64a()
		h.Write(row)
		s.cells[y], s.hashes[y] = row, h.Sum64()
	}
	return s
}

// colorIndex maps a vt10x colour to an xterm-256 index, or reports default.
func colorIndex(c vt10x.Color) (byte, bool) {
	switch {
	case c >= vt10x.DefaultFG:
		return 0, true
	case c < 256:
		return byte(c), false
	default: // 24-bit: nearest colour in the 6x6x6 cube
		r, g, b := int(c>>16&0xFF), int(c>>8&0xFF), int(c&0xFF)
		q := func(v int) int {
			if v < 48 {
				return 0
			}
			if v < 115 {
				return 1
			}
			return (v - 35) / 40
		}
		return byte(16 + 36*q(r) + 6*q(g) + q(b)), false
	}
}

func encodeGrid(s gridSnapshot, rows []int, bell bool) []byte {
	out := make([]byte, 0, 14+len(rows)*(2+s.cols*5))
	var b [2]byte
	put := func(v int) {
		binary.LittleEndian.PutUint16(b[:], uint16(v))
		out = append(out, b[:]...)
	}
	out = append(out, 'G', 1)
	put(s.cols)
	put(s.rows)
	put(s.cx)
	put(s.cy)
	var flags byte
	if s.cursor {
		flags |= 1
	}
	if bell {
		flags |= 2
	}
	out = append(out, flags)
	put(len(rows))
	for _, y := range rows {
		put(y)
		out = append(out, s.cells[y]...)
	}
	return out
}

func (s *server) handleGrid(w http.ResponseWriter, r *http.Request) {
	got := r.URL.Query().Get("t")
	if subtle.ConstantTimeCompare([]byte(got), []byte(s.token)) != 1 {
		http.Error(w, "bad token", http.StatusForbidden)
		return
	}
	conn, err := websocket.Accept(w, r, nil)
	if err != nil {
		return
	}
	defer conn.CloseNow()
	s.viewerJoined()
	defer s.viewerLeft()
	ctx := conn.CloseRead(r.Context()) // this stream only sends

	var sent []uint64
	var lastVersion uint64 = ^uint64(0)
	sentBells, firstFrame := uint64(0), true
	sentCols, sentRows, sentCx, sentCy, sentCursor := -1, -1, -1, -1, false
	tick := time.NewTicker(gridInterval)
	defer tick.Stop()
	ping := time.NewTicker(pingInterval)
	defer ping.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ping.C:
			if conn.Ping(ctx) != nil {
				return
			}
			continue
		case <-tick.C:
		}
		s.grid.mu.Lock()
		v := s.grid.version
		s.grid.mu.Unlock()
		if v == lastVersion {
			continue
		}
		snap := s.grid.snapshot()
		lastVersion = snap.version
		var rows []int
		if snap.cols != sentCols || snap.rows != sentRows {
			sent = make([]uint64, snap.rows)
			for y := range snap.rows {
				rows = append(rows, y)
			}
		} else {
			for y := range snap.rows {
				if snap.hashes[y] != sent[y] {
					rows = append(rows, y)
				}
			}
		}
		moved := snap.cx != sentCx || snap.cy != sentCy || snap.cursor != sentCursor
		bell := !firstFrame && snap.bells != sentBells // old bells are not replayed to a new viewer
		if len(rows) == 0 && !moved && !bell {
			sentBells, firstFrame = snap.bells, false
			continue
		}
		wctx, cancel := context.WithTimeout(ctx, 10*time.Second)
		err := conn.Write(wctx, websocket.MessageBinary, encodeGrid(snap, rows, bell))
		cancel()
		if err != nil {
			return
		}
		for _, y := range rows {
			sent[y] = snap.hashes[y]
		}
		sentBells, firstFrame = snap.bells, false
		sentCols, sentRows, sentCx, sentCy, sentCursor = snap.cols, snap.rows, snap.cx, snap.cy, snap.cursor
	}
}
