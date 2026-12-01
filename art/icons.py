"""Makes the app icons from art/head-mono-launcher.svg, the mark of the app: a black cat head with eye holes.

It writes colors.xml only: art/icon.py makes the app icon and its other forms.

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
    # The app icon, its layers, the splash, the notification icon, the logo and art/icon.svg come from art/icon.py.
    (RES / "values" / "colors.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by art/trace.py. Do not edit. -->\n<resources>\n'
        + "".join(f'  <color name="cat_{n}">#%02x%02x%02x</color>\n' % c for n, c in PALETTE.items())
        + "</resources>\n")



drawables()
