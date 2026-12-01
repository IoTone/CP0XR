package main

import "testing"

func TestCountBells(t *testing.T) {
	g := newGrid(10, 2)
	g.write([]byte("a\x07b"))                 // a real bell
	g.write([]byte("\x1b]0;title\x07"))       // OSC ended by BEL: not a bell
	g.write([]byte("\x1b]0;ti"))              // OSC split across writes
	g.write([]byte("tle\x07\x07"))            // ends the OSC, then a real bell
	g.write([]byte("\x1b]0;x\x1b\\\x07"))     // OSC ended by ESC \, then a bell
	g.write([]byte("\x1b[31mred\x1b[0m\x07")) // CSI does not hide a bell
	if g.bells != 4 {
		t.Fatalf("bells = %d, want 4", g.bells)
	}
}

func TestEncodeGridBellFlag(t *testing.T) {
	g := newGrid(3, 1)
	g.write([]byte("hi"))
	s := g.snapshot()
	if b := encodeGrid(s, []int{0}, true); b[10]&2 == 0 {
		t.Fatal("bell flag not set")
	}
	if b := encodeGrid(s, []int{0}, false); b[10]&2 != 0 {
		t.Fatal("bell flag set without a bell")
	}
}
