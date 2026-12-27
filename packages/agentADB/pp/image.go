package pp

import (
	"fmt"
	"image"
	"image/color"
	"image/draw"
	"image/png"
	"os"
)

func rgba(m image.Image) *image.RGBA {
	if r, ok := m.(*image.RGBA); ok && r.Rect.Min == (image.Point{}) {
		return r
	}
	r := image.NewRGBA(image.Rect(0, 0, m.Bounds().Dx(), m.Bounds().Dy()))
	draw.Draw(r, r.Rect, m, m.Bounds().Min, draw.Src)
	return r
}

// shrink scales a picture down to the width: each new pixel is the mean of the old ones under it.
func shrink(m *image.RGBA, width int) *image.RGBA {
	w, h := m.Rect.Dx(), m.Rect.Dy()
	if w <= width {
		return m
	}
	height := max(1, h*width/w)
	out := image.NewRGBA(image.Rect(0, 0, width, height))
	for y := range height {
		y1, y2 := y*h/height, max((y+1)*h/height, y*h/height+1)
		for x := range width {
			x1, x2 := x*w/width, max((x+1)*w/width, x*w/width+1)
			var sum [3]int
			for sy := y1; sy < y2; sy++ {
				for i := sy*m.Stride + x1*4; i < sy*m.Stride+x2*4; i += 4 {
					sum[0] += int(m.Pix[i])
					sum[1] += int(m.Pix[i+1])
					sum[2] += int(m.Pix[i+2])
				}
			}
			n := (y2 - y1) * (x2 - x1)
			out.SetRGBA(x, y, color.RGBA{uint8(sum[0] / n), uint8(sum[1] / n), uint8(sum[2] / n), 255})
		}
	}
	return out
}

func loadPNG(path string) *image.RGBA {
	f, err := os.Open(path)
	if err != nil {
		panic(fail{1, "pp: " + err.Error()})
	}
	defer f.Close()
	m, err := png.Decode(f)
	if err != nil {
		panic(fail{1, "pp: " + path + ": " + err.Error()})
	}
	return rgba(m)
}

// compare says which part of a 24 px grid differs between two pictures. A difference of 24 grey levels or less does not count.
func compare(a, b *image.RGBA) string {
	const cell = 24
	w, h := a.Rect.Dx(), a.Rect.Dy()
	if a.Rect != b.Rect {
		return fmt.Sprintf("sizes differ: %dx%d vs %dx%d", w, h, b.Rect.Dx(), b.Rect.Dy())
	}
	diff := func(x, y uint8) int { return max(int(x)-int(y), int(y)-int(x)) }
	hits := map[image.Point]bool{}
	area := image.Rectangle{}
	for y := range h {
		for x := range w {
			i, j := a.PixOffset(x, y), b.PixOffset(x, y)
			grey := (diff(a.Pix[i], b.Pix[j])*19595 + diff(a.Pix[i+1], b.Pix[j+1])*38470 + diff(a.Pix[i+2], b.Pix[j+2])*7471 + 0x8000) >> 16
			if p := (image.Point{X: x / cell, Y: y / cell}); grey > 24 && !hits[p] {
				hits[p] = true
				area = area.Union(image.Rect(p.X*cell, p.Y*cell, (p.X+1)*cell, (p.Y+1)*cell))
			}
		}
	}
	if len(hits) == 0 {
		return "same"
	}
	return fmt.Sprintf("%.1f%% of the grid changed\nchanged area: x %d-%d, y %d-%d", 100*float64(len(hits)*cell*cell)/float64(w*h),
		area.Min.X, area.Max.X, area.Min.Y, area.Max.Y)
}
