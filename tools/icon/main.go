// icon draws the app icons, 256x256 PNG, anti-aliased with signed distances:
//
//	go run ./tools/icon packaging/cp0xr.png              terminal wearing AR glasses
//	go run ./tools/icon -hdmi packaging/hdmi-console/hdmi-console.png
//	                                                     monitor with a keyboard
package main

import (
	"fmt"
	"image"
	"image/color"
	"image/png"
	"math"
	"os"
)

const size = 256

type rgb struct{ r, g, b float64 }

var (
	bgTop    = rgb{11, 3, 32}
	bgBottom = rgb{42, 8, 69}
	winFill  = rgb{8, 18, 38}
	cyan     = rgb{5, 217, 232}
	mint     = rgb{92, 255, 200}
	magenta  = rgb{255, 42, 109}
)

// distance to a rounded box centred at (cx, cy) with half size (hx, hy)
func roundBox(x, y, cx, cy, hx, hy, r float64) float64 {
	qx := math.Abs(x-cx) - (hx - r)
	qy := math.Abs(y-cy) - (hy - r)
	out := math.Hypot(math.Max(qx, 0), math.Max(qy, 0))
	return out + math.Min(math.Max(qx, qy), 0) - r
}

// distance to the segment a-b
func segment(x, y, ax, ay, bx, by float64) float64 {
	px, py, dx, dy := x-ax, y-ay, bx-ax, by-ay
	t := math.Max(0, math.Min(1, (px*dx+py*dy)/(dx*dx+dy*dy)))
	return math.Hypot(px-dx*t, py-dy*t)
}

func cover(d float64) float64 { return math.Max(0, math.Min(1, 0.5-d)) }

func main() {
	args := os.Args[1:]
	draw := drawCP0XR
	if len(args) > 0 && args[0] == "-hdmi" {
		draw, args = drawHDMI, args[1:]
	}
	if len(args) != 1 {
		fmt.Fprintln(os.Stderr, "usage: icon [-hdmi] out.png")
		os.Exit(2)
	}
	img := image.NewRGBA(image.Rect(0, 0, size, size))
	for py := 0; py < size; py++ {
		for px := 0; px < size; px++ {
			x, y := float64(px)+0.5, float64(py)+0.5
			t := y / size
			c := rgb{bgTop.r + (bgBottom.r-bgTop.r)*t, bgTop.g + (bgBottom.g-bgTop.g)*t, bgTop.b + (bgBottom.b-bgTop.b)*t}
			over := func(col rgb, a float64) {
				c = rgb{c.r + (col.r-c.r)*a, c.g + (col.g-c.g)*a, c.b + (col.b-c.b)*a}
			}
			draw(x, y, over)
			img.Set(px, py, color.RGBA{uint8(c.r + 0.5), uint8(c.g + 0.5), uint8(c.b + 0.5), 255})
		}
	}
	f, err := os.Create(args[0])
	if err != nil {
		panic(err)
	}
	defer f.Close()
	if err := png.Encode(f, img); err != nil {
		panic(err)
	}
}

type painter func(col rgb, a float64)

// HDMI Console: a monitor showing a prompt, with a keyboard in front.
func drawHDMI(x, y float64, over painter) {
	screen := roundBox(x, y, 128, 98, 96, 64, 14)
	over(winFill, cover(screen))
	over(cyan, cover(math.Abs(screen)-4))
	stand := math.Min(segment(x, y, 128, 162, 128, 180)-5, segment(x, y, 100, 182, 156, 182)-4)
	over(cyan, cover(stand))
	prompt := math.Min(math.Min(
		segment(x, y, 70, 82, 92, 98),
		segment(x, y, 92, 98, 70, 114)),
		segment(x, y, 104, 114, 140, 114))
	over(mint, 0.25*cover(prompt-9))
	over(mint, cover(prompt-4.5))
	kb := roundBox(x, y, 128, 216, 92, 26, 10)
	over(winFill, cover(kb))
	over(magenta, cover(math.Abs(kb)-4))
	for row := 0; row < 2; row++ {
		for col := 0; col < 7; col++ {
			k := roundBox(x, y, 62+float64(col)*22, 206+float64(row)*20, 6, 5, 2)
			over(magenta, 0.9*cover(k))
		}
	}
}

// CP0XR: a neon terminal window with a >_ prompt, wearing AR glasses.
func drawCP0XR(x, y float64, over painter) {
	{
		{

			// terminal window
			win := roundBox(x, y, 128, 152, 98, 70, 16)
			over(winFill, cover(win))
			over(cyan, cover(math.Abs(win)-4))
			over(cyan, cover(segment(x, y, 38, 112, 218, 112)-2)*cover(win))

			// >_ prompt, with a soft glow
			prompt := math.Min(math.Min(
				segment(x, y, 64, 132, 94, 156),
				segment(x, y, 94, 156, 64, 180)),
				segment(x, y, 108, 180, 150, 180))
			over(mint, 0.25*cover(prompt-10))
			over(mint, cover(prompt-5))

			// AR glasses over the top of the window
			left := roundBox(x, y, 86, 66, 38, 25, 14)
			right := roundBox(x, y, 170, 66, 38, 25, 14)
			lens := math.Min(left, right)
			over(magenta, 0.30*cover(lens))
			frame := math.Min(math.Abs(lens)-4.5,
				math.Min(segment(x, y, 122, 60, 134, 60)-4,
					math.Min(segment(x, y, 48, 58, 22, 50)-4, segment(x, y, 208, 58, 234, 50)-4)))
			over(magenta, 0.25*cover(frame-6))
			over(magenta, cover(frame))
			// a glint on each lens
			glint := math.Min(segment(x, y, 66, 56, 80, 48), segment(x, y, 150, 56, 164, 48))
			over(rgb{255, 255, 255}, 0.8*cover(glint-2.5))

		}
	}
}
