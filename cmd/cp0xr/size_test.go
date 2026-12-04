package main

import (
	"strings"
	"testing"

	"github.com/creack/pty"
)

func TestScrollTo(t *testing.T) {
	for _, c := range []struct{ start, pos, view, total, want int }{
		{0, 3, 10, 24, 0},    // cursor already visible: stay
		{0, 15, 10, 24, 6},   // below: scroll just enough
		{6, 2, 10, 24, 2},    // above: scroll up to it
		{20, 23, 10, 24, 14}, // never past the end
		{0, 5, 10, 4, 0},     // big window over a small screen
	} {
		if got := scrollTo(c.start, c.pos, c.view, c.total); got != c.want {
			t.Errorf("scrollTo(%d,%d,%d,%d) = %d, want %d", c.start, c.pos, c.view, c.total, got, c.want)
		}
	}
}

func TestViewportFollowsCursor(t *testing.T) {
	g := newGrid(80, 24)
	for i := 0; i < 20; i++ {
		g.write([]byte("line\r\n"))
	}
	g.write([]byte("HERE"))
	z := &sizer{local: pty.Winsize{Cols: 45, Rows: 10}}
	out := string(z.viewport(g.snapshot()))
	if !strings.Contains(out, "HERE") {
		t.Fatalf("the cursor's line is not in the window: %q", out)
	}
	if z.top != 20-10+1 {
		t.Fatalf("top = %d, want 11", z.top)
	}
	if !strings.Contains(out, "\x1b[10;5H") { // cursor: last local row, after HERE
		t.Fatalf("cursor not placed after HERE: %q", out[len(out)-20:])
	}
}

// A full screen program leaves the cursor at the right edge; when the shell
// prompt returns at column 0 the window must come back with it.
func TestViewportReturnsToLeftEdge(t *testing.T) {
	g := newGrid(100, 21)
	z := &sizer{local: pty.Winsize{Cols: 45, Rows: 10}}
	g.write([]byte("\x1b[5;90Hright"))
	z.viewport(g.snapshot())
	if z.left == 0 {
		t.Fatal("the window did not follow the cursor to the right")
	}
	g.write([]byte("\x1b[21;1H\r$ echo hi"))
	out := string(z.viewport(g.snapshot()))
	if z.left != 0 {
		t.Fatalf("left = %d, want 0", z.left)
	}
	if !strings.Contains(out, "$ echo hi") {
		t.Fatalf("the prompt is not in the window: %q", out)
	}
}

func TestSgrFor(t *testing.T) {
	if got := sgrFor(0, 0, 32|64); got != "\x1b[0m" {
		t.Errorf("default = %q", got)
	}
	if got := sgrFor(9, 4, 4|1); got != "\x1b[0;1;7;31;44m" {
		t.Errorf("bright red on blue, bold reverse = %q", got)
	}
	if got := sgrFor(200, 0, 64); got != "\x1b[0m" {
		t.Errorf("256-colour fg should fall back to default, got %q", got)
	}
}
