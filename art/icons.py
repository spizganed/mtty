"""Makes the app icons from art/head-mono-launcher.svg, the mark of the app: a black cat head with eye holes.

It writes the Android drawables (launcher, monochrome and notification icons, splash, logos), art/icon.svg and colors.xml.

Run: python3 art/icons.py
"""
import re
from pathlib import Path

ART = Path(__file__).parent
SIZE = 1024

# One palette for the icons. The app uses the same colours.
PALETTE = {
    "black": (0x17, 0x19, 0x18),
    "shade": (0x30, 0x33, 0x34),
    "grey": (0x58, 0x5c, 0x5f),
    "mauve": (0x74, 0x5a, 0x5e),
    "orange": (0xc8, 0x88, 0x14),
    "white": (0xe8, 0xe4, 0xde),
}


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
    # art/head-mono-launcher.svg is the mark: the cat head alone, with no whiskers, cut at a round chin.
    launcher = svg_paths("head-mono-launcher")
    black = "#FF%02X%02X%02X" % PALETTE["black"]
    orange = "#%02x%02x%02x" % PALETTE["orange"]
    # Adaptive icon, 108 dp: the head cut out in black on the orange background layer. The eyes are
    # holes, so the orange shows through them. The head is 64 dp high and centred. The monochrome
    # layer of a themed icon uses the same shape and the same place.
    hx, hy, hw, hh = 254, 137, 517, 578  # the box of the head in picture px
    scale = 64 / hh
    centre = (54 - scale * (hx + hw / 2), 54 - scale * (hy + hh / 2))
    # The mark is black on cat orange.
    vector("ic_launcher_foreground", launcher, 108, 108, scale, centre, black)
    vector("ic_launcher_monochrome", launcher, 108, 108, scale, centre, "#FFFFFFFF")
    # One cutout everywhere: the notification icon (21 dp high in 24 dp), the logos and the bubble use the launcher head.
    nx, ny, nw, nh = hx, hy, hw, hh
    ns = 21 / nh
    vector("ic_notify", launcher, 24, 24, ns, (12 - ns * (nx + nw / 2), 12 - ns * (ny + nh / 2)), "#FFFFFFFF")
    # The splash: the launcher head, 0.72 of its size and 4 dp low, on an orange disc of radius 36 (the 2/3 circle that a splash icon shows).
    vector("splash_head", launcher, 108, 108, scale * 0.72, (54 - 0.72 * (54 - centre[0]), 58 - 0.72 * (54 - centre[1])), black,
           backdrop=("@color/cat_orange", "M54,18 A36,36 0 1,1 53.99,18 Z"))
    # The head alone on a transparent ground, for the top bar pill: black, with the eyes as holes.
    vector("logo_head_cut", launcher, 28, SIZE, 1, 0, "#FF000000", crop=(nx, ny, nw, nh))
    # art/icon.svg: the launcher icon as one SVG (the README, GitHub, the web): the black head on an orange circle.
    k = 1024 / 108 * scale
    black_hex = "#%02x%02x%02x" % PALETTE["black"]
    ox, oy = 1024 / 108 * centre[0], 1024 / 108 * centre[1]
    body = "".join(f'<g transform="translate({ox:.2f},{oy:.2f}) scale({k:.5f})"><path fill="{black_hex}" transform="{t}" d="{d}"/></g>' for _, t, d in launcher)
    (ART / "icon.svg").write_text('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024">'
                                  f'<circle cx="512" cy="512" r="512" fill="{orange}"/>{body}</svg>\n')
    (RES / "values" / "colors.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by art/trace.py. Do not edit. -->\n<resources>\n'
        + "".join(f'  <color name="cat_{n}">#%02x%02x%02x</color>\n' % c for n, c in PALETTE.items())
        + "</resources>\n")



drawables()
