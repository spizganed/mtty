"""Turns the cat pictures in art/source into flat SVGs with potrace.

The source pictures have a painted checkerboard, not real transparency. This script removes it,
reduces the cat to a few flat colours, traces each colour with potrace and stacks the layers.
Each layer covers its own colour and all colours above it, so no gaps show between colours.

It also writes the Android drawables (launcher, monochrome and notification icons, logos) and colors.xml.

Run: python3 art/trace.py   (needs numpy, Pillow and potrace)
"""
import re
import subprocess
import tempfile
from collections import deque
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ART = Path(__file__).parent
SIZE = 1024

# One palette for every picture. The app uses the same colours.
PALETTE = {
    "black": (0x17, 0x19, 0x18),
    "shade": (0x30, 0x33, 0x34),
    "grey": (0x58, 0x5c, 0x5f),
    "mauve": (0x74, 0x5a, 0x5e),
    "orange": (0xc8, 0x88, 0x14),
    "white": (0xe8, 0xe4, 0xde),
}


def nearest(rgb, skip=()):
    """The palette index of each pixel. Colours in `skip` are not used."""
    colors = np.array([c if n not in skip else (1e6,) * 3 for n, c in PALETTE.items()], float)
    return ((rgb[..., None, :] - colors) ** 2).sum(-1).argmin(-1)


def checker_background(rgb):
    """The painted checkerboard: light grey pixels joined to the picture edge."""
    h, w, _ = rgb.shape
    light = (rgb.min(-1) > 150) & (np.ptp(rgb, -1) < 30)
    bg = np.zeros((h, w), bool)
    q = deque((y, x) for y in range(h) for x in (0, w - 1)) + deque((y, x) for x in range(w) for y in (0, h - 1))
    while q:
        y, x = q.popleft()
        if 0 <= y < h and 0 <= x < w and light[y, x] and not bg[y, x]:
            bg[y, x] = True
            q.extend(((y + 1, x), (y - 1, x), (y, x + 1), (y, x - 1)))
    return bg


def circle_background(rgb):
    """Everything outside the orange disc of the head picture."""
    orange = (rgb[..., 0] > 150) & (rgb[..., 1] > 90) & (rgb[..., 2] < 80)
    ys, xs = np.nonzero(orange)
    cy, cx = (ys.min() + ys.max()) / 2, (xs.min() + xs.max()) / 2
    r = (xs.max() - xs.min()) / 2 - 10
    yy, xx = np.mgrid[: rgb.shape[0], : rgb.shape[1]]
    return (yy - cy) ** 2 + (xx - cx) ** 2 > r * r


def component(mask, y, x):
    """The pixels of `mask` joined to (y, x)."""
    out = np.zeros_like(mask)
    q = deque([(y, x)])
    h, w = mask.shape
    while q:
        y, x = q.popleft()
        if 0 <= y < h and 0 <= x < w and mask[y, x] and not out[y, x]:
            out[y, x] = True
            q.extend(((y + 1, x), (y - 1, x), (y, x + 1), (y, x - 1)))
    return out


def morph(mask, op, k):
    """A Min or Max filter of size k on a boolean mask."""
    f = ImageFilter.MinFilter if op == "min" else ImageFilter.MaxFilter
    return np.asarray(Image.fromarray((mask * 255).astype(np.uint8)).filter(f(k))) > 0


def whiskers(shape, tips, face_x=SIZE // 2, root=75, width=4):
    """The mask of all whiskers, white. `tips` marks the part beyond the face.

    Each tip cluster gets a line fitted to it. The line runs on to `root` px from the face centre line (the whisker pad), because the part over the fur is
    too dark to find. The tip pixels stay as they are: they keep the taper.
    """
    out = tips.copy()
    seen = np.zeros_like(tips)
    canvas = Image.new("L", (shape[1], shape[0]), 0)
    draw = ImageDraw.Draw(canvas)
    for y, x in zip(*np.nonzero(tips)):
        if seen[y, x]:
            continue
        part = component(tips, y, x)
        seen |= part
        ys, xs = np.nonzero(part)
        if len(ys) < 150:
            continue
        pts = np.stack([xs, ys], 1).astype(float)
        mid = pts.mean(0)
        axis = np.linalg.svd(pts - mid)[2][0]
        if axis[0] * (face_x - mid[0]) < 0:
            axis = -axis  # points toward the face
        t = (pts - mid) @ axis
        inner = mid + axis * t.max()
        reach = max(0.0, (abs(inner[0] - face_x) - root) / abs(axis[0]))
        draw.line([tuple(inner - axis * 10), tuple(inner + axis * reach)], fill=255, width=width)
    return out | (np.asarray(canvas) > 0)


def wedge_path(tips, face_x=SIZE // 2, root=75, root_w=10.0, tip_w=2.0):
    """The whiskers as exact vector shapes: one SVG path, in picture px. Each is a wedge with a round tip.

    Was: the wedges drawn into pixels 4 times larger and traced with potrace; large icons still showed steps on the edges.
    Is: the outline itself, so it is smooth at every size."""
    seen = np.zeros_like(tips)
    parts = []
    for y, x in zip(*np.nonzero(tips)):
        if seen[y, x]:
            continue
        part = component(tips, y, x)
        seen |= part
        ys, xs = np.nonzero(part)
        if len(ys) < 150:
            continue
        pts = np.stack([xs, ys], 1).astype(float)
        mid = pts.mean(0)
        axis = np.linalg.svd(pts - mid)[2][0]
        if axis[0] * (face_x - mid[0]) < 0:
            axis = -axis  # points toward the face
        t = (pts - mid) @ axis
        tip = mid + axis * t.min()
        inner = mid + axis * t.max()
        base = inner + axis * max(0.0, (abs(inner[0] - face_x) - root) / abs(axis[0]))
        n = np.array([-axis[1], axis[0]])
        a1, a2 = tip + n * tip_w / 2, tip - n * tip_w / 2
        b1, b2 = base + n * root_w / 2, base - n * root_w / 2
        f = lambda p: f"{p[0]:.2f},{p[1]:.2f}"
        r = tip_w / 2
        parts.append(f"M{f(a1)} L{f(b1)} L{f(b2)} L{f(a2)} A{r:g},{r:g} 0 0,1 {f(a1)} Z")
    return " ".join(parts)


def trace(mask):
    """One potrace path ("d" attribute) for a boolean mask, in picture pixels."""
    with tempfile.TemporaryDirectory() as d:
        pbm, svg = Path(d) / "m.pbm", Path(d) / "m.svg"
        Image.fromarray((~mask * 255).astype(np.uint8)).convert("1").save(pbm)
        subprocess.run(["potrace", "-s", "--flat", "-t", "30", "-a", "1.1", "-O", "0.6", "-o", svg, pbm], check=True)
        text = svg.read_text()
    m = re.search(r'transform="([^"]+)"', text)
    paths = re.findall(r' d="([^"]+)"', text)
    return m.group(1), " ".join(paths)


def to_svg(name, rgb, fg, white=None):
    """Traces `rgb` inside `fg`. The mask `white` (the whiskers) is white, whatever the picture holds."""
    labels = nearest(rgb)
    # A mode filter removes single stray pixels, so potrace makes fewer tiny shapes.
    labels = np.asarray(Image.fromarray(labels.astype(np.uint8)).filter(ImageFilter.ModeFilter(7))).astype(int)
    if white is not None:
        fg = fg | white
        labels[white] = list(PALETTE).index("white")
    labels[~fg] = -1
    colors = list(PALETTE.values())
    # Biggest colour first: it is the base layer and covers the whole shape.
    order = sorted(range(len(colors)), key=lambda i: -(labels == i).sum())
    layers = []
    for n, i in enumerate(order):
        mask = np.isin(labels, order[n:]) if n else fg
        if (labels == i).sum() < 40:
            continue
        transform, d = trace(mask)
        layers.append(f'  <path fill="#%02x%02x%02x" transform="{transform}" d="{d}"/>' % colors[i])
    svg = f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {SIZE} {rgb.shape[0]}">\n' + "\n".join(layers) + "\n</svg>\n"
    (ART / f"{name}.svg").write_text(svg)
    print(name, len(layers), "layers", len(svg) // 1024, "KB")


def silhouette(name, *layers, extra=None):
    """Black shapes, one path for each (mask, up) layer. A mask `up` times larger traces finer: its transform scales back.
    `extra`: a path in picture px (the vector whiskers)."""
    out = []
    for mask, up in layers:
        transform, d = trace(mask)
        if up != 1:
            tx, ty, sx, sy = [float(v) for v in re.findall(r"-?[\d.]+", transform)]
            transform = f"translate({tx / up:g},{ty / up:g}) scale({sx / up:g},{sy / up:g})"
        out.append(f'  <path fill="#000000" transform="{transform}" d="{d}"/>\n')
    if extra:
        out.append(f'  <path fill="#000000" transform="translate(0,0) scale(1,1)" d="{extra}"/>\n')
    (ART / f"{name}.svg").write_text(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {SIZE} {SIZE}">\n' + "".join(out) + "</svg>\n")


RES = ART.parent / "app/src/main/res"


def svg_paths(name):
    """(fill, transform, d) of each path in art/<name>.svg."""
    text = (ART / f"{name}.svg").read_text()
    return re.findall(r'<path fill="([^"]+)" transform="([^"]+)" d="([^"]+)"', text)


def vector(name, paths, size_dp, viewport, scale, shift, fill=None, crop=None, backdrop=None):
    """An Android vector drawable. The 1024 px picture goes to `scale` and `shift` in the viewport.

    `crop` = (x, y, w, h) in picture px: the viewport shows only that part and `size_dp` is the height."""
    if crop:
        x0, y0, w, h = crop
        vw, vh, sx, sy, wdp = w, h, -x0, -y0, size_dp * w / h
    else:
        vw = vh = viewport
        sx, sy = shift if isinstance(shift, tuple) else (shift, shift)
        wdp = size_dp
    groups = [f'  <path android:fillColor="{backdrop[0]}" android:pathData="{backdrop[1]}" />'] if backdrop else []
    for color, transform, d in paths:
        t = [float(v) for v in re.findall(r"-?[\d.]+", transform)]  # translate(x,y) scale(sx,sy)
        groups.append(
            f'  <group android:translateX="{sx}" android:translateY="{sy}" android:scaleX="{scale}" android:scaleY="{scale}">\n'
            f'    <group android:translateX="{t[0]}" android:translateY="{t[1]}" android:scaleX="{t[2]}" android:scaleY="{t[3]}">\n'
            f'      <path android:fillColor="{fill or color}" android:pathData="{d}" />\n'
            f'    </group>\n  </group>')
    (RES / "drawable" / f"{name}.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by art/trace.py. Do not edit. -->\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        f'    android:width="{wdp:g}dp" android:height="{size_dp}dp" android:viewportWidth="{vw}" android:viewportHeight="{vh}">\n'
        + "\n".join(groups) + "\n</vector>\n")


def drawables():
    head, cat = svg_paths("head"), svg_paths("cat")
    mono, small = svg_paths("head-mono-bold"), svg_paths("head-mono-small")
    # The launcher icon keeps the head of 2026-11-12 (art/head-mono-launcher.svg, long traced whiskers): the user
    # found it better than the head with wedge whiskers. trace.py does not write that file.
    # The file is the head alone, cut at a round chin: no chest and no ">_" tag (2026-11-13).
    launcher = svg_paths("head-mono-launcher")
    black = "#FF%02X%02X%02X" % PALETTE["black"]
    head_fg = svg_paths("head-fg")
    orange = "#%02x%02x%02x" % PALETTE["orange"]
    # Adaptive icon, 108 dp: the head cut out in black on the orange background layer. The eyes are
    # holes, so the orange shows through them. The head is 74 dp wide and centred. The monochrome
    # layer of a themed icon uses the same shape and the same place.
    hx, hy, hw, hh = 170, 120, 684, 580
    scale = 74 / hw
    centre = (54 - scale * (hx + hw / 2), 54 - scale * (hy + hh / 2))
    # The mark is black on cat orange. Was: white on black; the user found it weak as the app icon (2026-11-13).
    vector("ic_launcher_foreground", launcher, 108, 108, scale, centre, black)
    vector("ic_launcher_monochrome", launcher, 108, 108, scale, centre, "#FFFFFFFF")
    # The notification icon is the same head, 20 dp wide and centred in 24 dp, so the ears and the
    # eyes show. The whole picture scaled down sat high and small.
    ns = 20 / hw
    vector("ic_notify", small, 24, 24, ns, (12 - ns * (hx + hw / 2), 12 - ns * (hy + hh / 2)), "#FFFFFFFF")
    # The splash: the launcher head, 0.72 of its size and 4 dp low, on an orange disc of radius 36 (the 2/3 circle that a splash icon shows).
    vector("splash_head", launcher, 108, 108, scale * 0.72, (54 - 0.72 * (54 - centre[0]), 58 - 0.72 * (54 - centre[1])), black,
           backdrop=("@color/cat_orange", "M54,18 A36,36 0 1,1 53.99,18 Z"))
    # The head alone on a transparent ground, for the top bar pill: black, with the eyes as holes.
    vector("logo_head_cut", mono, 28, SIZE, 1, 0, "#FF000000", crop=(170, 120, 684, 580))
    # art/icon.svg: the launcher icon as one SVG (the README, GitHub, the web): the black head on an orange rounded square.
    k = 1024 / 108 * scale
    black_hex = "#%02x%02x%02x" % PALETTE["black"]
    ox, oy = 1024 / 108 * centre[0], 1024 / 108 * centre[1]
    body = "".join(f'<g transform="translate({ox:.2f},{oy:.2f}) scale({k:.5f})"><path fill="{black_hex}" transform="{t}" d="{d}"/></g>' for _, t, d in launcher)
    (ART / "icon.svg").write_text('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024">'
                                  f'<rect width="1024" height="1024" rx="230" fill="{orange}"/>{body}</svg>\n')
    (RES / "values" / "colors.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by art/trace.py. Do not edit. -->\n<resources>\n'
        + "".join(f'  <color name="cat_{n}">#%02x%02x%02x</color>\n' % c for n, c in PALETTE.items())
        + "</resources>\n")


def chest_runs_on(head, disc, extra=256):
    """The cat of the head picture with eye holes filled, and the chest run on `extra` px below the disc.

    The disc cuts the chest flat. The adaptive icon mask is wider than the disc, so the cut shows.
    """
    orange = (head[..., 0] > 150) & (head[..., 1] > 90) & (head[..., 2] < 80) & (head[..., 0] - head[..., 2] > 100)
    cat = component(disc & ~orange, SIZE // 2, SIZE // 2)
    cat = ~component(~cat, 0, 0)  # fills the eyes, which are enclosed orange
    rgb = np.concatenate([head, np.zeros((extra, SIZE, 3), int)])
    fg = np.concatenate([cat, np.zeros((extra, SIZE), bool)])
    for x in range(SIZE):
        ys = np.nonzero(cat[:, x])[0]
        if len(ys) and ys.max() > SIZE * 0.85:
            rgb[ys.max() + 1 :, x] = tuple(PALETTE["black"])
            fg[ys.max() + 1 :, x] = True
    return rgb, fg


def main():
    head = np.asarray(Image.open(ART / "source/head.webp").convert("RGB")).astype(int)
    cat = np.asarray(Image.open(ART / "source/cat.webp").convert("RGB")).astype(int)
    head_fg = ~circle_background(head) & ~checker_background(head)
    orange = (head[..., 0] > 150) & (head[..., 1] > 90) & (head[..., 2] < 80) & (head[..., 0] - head[..., 2] > 100)
    band = np.zeros(head_fg.shape, bool)
    band[500:700] = True
    # Whiskers of the head: the dark lines on the orange. The rim of the disc is not a whisker.
    yy, xx = np.mgrid[:SIZE, :SIZE]
    inner = (yy - 489) ** 2 + (xx - 511) ** 2 < (0.92 * 458) ** 2
    shape = component(head_fg & ~orange, SIZE // 2, SIZE // 2)
    head_tips = shape & ~morph(morph(shape, "min", 25), "max", 31) & band & inner
    head_white = whiskers(head_fg.shape, head_tips)
    to_svg("head", head, head_fg, head_white)
    rgb_fg, fg_fg = chest_runs_on(head, head_fg)
    to_svg("head-fg", rgb_fg, fg_fg, np.concatenate([head_white, np.zeros((len(fg_fg) - SIZE, SIZE), bool)]))
    # The cat picture: the whiskers beyond the face are the pixels outside the body that are not checkerboard.
    cat_bg = checker_background(cat)
    cat_fg = ~cat_bg
    body = morph(morph(cat_fg, "min", 25), "max", 31)
    cat_band = np.zeros(cat_fg.shape, bool)
    cat_band[260:450] = True
    cat_white = whiskers(cat_fg.shape, cat_fg & ~body & cat_band)
    to_svg("cat", cat, cat_fg, cat_white)
    # The head alone, without the disc: the cat pixels inside the disc, for the monochrome icon.
    # The mark of the app: the head as traced, and the whiskers as exact vector wedges, so they stay smooth at every size.
    silhouette("head-mono", (shape & ~head_tips, 1), extra=wedge_path(head_tips))
    # Thicker whiskers for the icons, so they keep their shape on a small screen size. Was: one thin set, and the
    # whiskers broke into pixels in the launcher and the notification icon.
    silhouette("head-mono-bold", (shape & ~head_tips, 1), extra=wedge_path(head_tips, root_w=22.0, tip_w=10.0))
    silhouette("head-mono-small", (shape & ~head_tips, 1), extra=wedge_path(head_tips, root_w=46.0, tip_w=30.0))
    drawables()


main()
