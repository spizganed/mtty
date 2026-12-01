"""Writes the mtty icon drawables: the cat head as a terminal window (black) with an orange prompt (> and the cursor).

Run from the repo root: python3 art/icon.py. The launcher icon, its monochrome layer, the splash and the notification icon
share one head path, so they always match.
"""
import math

HEAD = ("M31,44 L33,27 Q33.6,23.5 36.6,25.6 L47,33 L61,33 L71.4,25.6 Q74.4,23.5 75,27 L77,44 L77,70 "
        "Q77,80 67,80 L41,80 Q31,80 31,70 Z")
STROKE = 4.2
CHEVRON = [(41, 50), (49, 56), (41, 62)]
CURSOR = (53, 59, 14, 4.4)  # x, y, width, height
SCALE, PIVOT = 1.12, (54, 52.5)
RES = "app/src/main/res/drawable/"


def chevron_outline():
    """The chevron stroke as a closed polygon, for the layers that cut the prompt out of the head (even-odd fill)."""
    h = STROKE / 2
    (ax, ay), (bx, by), (cx, cy) = CHEVRON
    def normal(x1, y1, x2, y2):
        d = math.hypot(x2 - x1, y2 - y1)
        return (-(y2 - y1) / d * h, (x2 - x1) / d * h)
    n1, n2 = normal(ax, ay, bx, by), normal(bx, by, cx, cy)
    tip = h / math.sin(math.atan2(6, 8) * 2 / 2 + math.pi / 2 - math.atan2(6, 8))  # the miter at the tip
    pts = [(ax - n1[0], ay - n1[1]), (bx + tip, by), (cx - n2[0], cy - n2[1]),
           (cx + n2[0], cy + n2[1]), (bx - tip * 0.9, by), (ax + n1[0], ay + n1[1])]
    return "M" + " L".join(f"{x:.2f},{y:.2f}" for x, y in pts) + " Z"


def cursor_rect():
    x, y, w, hh = CURSOR
    return f"M{x},{y} L{x + w},{y} L{x + w},{y + hh} L{x},{y + hh} Z"


def group(inner, scale=SCALE, pivot=PIVOT):
    return (f'  <group android:pivotX="{pivot[0]}" android:pivotY="{pivot[1]}" android:scaleX="{scale}" android:scaleY="{scale}">\n'
            f"{inner}  </group>\n")


def vector(body, size=108, view=108):
    return ('<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by art/icon.py. Do not edit. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            f'    android:width="{size}dp" android:height="{size}dp" android:viewportWidth="{view}" android:viewportHeight="{view}">\n'
            f"{body}</vector>\n")


prompt = (f'    <path android:strokeColor="@color/icon_orange" android:strokeWidth="{STROKE}" android:strokeLineCap="round" '
          f'android:strokeLineJoin="round" android:pathData="M{CHEVRON[0][0]},{CHEVRON[0][1]} L{CHEVRON[1][0]},{CHEVRON[1][1]} L{CHEVRON[2][0]},{CHEVRON[2][1]}" />\n'
          f'    <path android:fillColor="@color/icon_orange" android:pathData="{cursor_rect()}" />\n')
head = f'    <path android:fillColor="#FF000000" android:pathData="{HEAD}" />\n'
cut = f'    <path android:fillColor="#FFFFFFFF" android:fillType="evenOdd" android:pathData="{HEAD} {chevron_outline()} {cursor_rect()}" />\n'

open(RES + "ic_launcher_foreground.xml", "w").write(vector(group(head + prompt)))
open(RES + "ic_launcher_monochrome.xml", "w").write(vector(group(cut)))
# The splash: the head on its orange disc (Android shows the icon inside a circle of 2/3 of its size).
disc = '  <path android:fillColor="@color/icon_orange" android:pathData="M54,18 A36,36 0 1,1 53.99,18 Z" />\n'
open(RES + "splash_head.xml", "w").write(vector(disc + group(head + prompt, scale=0.9)))
# The notification icon: the system tints it, so only the shape counts. 24 dp, the head fills it.
open(RES + "ic_notify.xml", "w").write(vector(group(cut.replace("#FFFFFFFF", "#FFFFFFFF"), scale=1.0, pivot=(54, 52.5)).replace(
    '<group android:pivotX="54" android:pivotY="52.5" android:scaleX="1.0" android:scaleY="1.0">',
    '<group android:translateX="-6.5" android:translateY="-5.5" android:scaleX="0.34" android:scaleY="0.34">'), size=24, view=24))
print("written")

# The SVG icon for the README and the web site: the orange disc with the head, 1024 px.
svg = ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="1024" height="1024">'
       '<circle cx="54" cy="54" r="54" fill="#FF9F0A"/>'
       f'<g transform="translate({PIVOT[0]} {PIVOT[1]}) scale({SCALE * 1.04}) translate({-PIVOT[0]} {-PIVOT[1]})">'
       f'<path fill="#000" d="{HEAD}"/>'
       f'<path fill="none" stroke="#FF9F0A" stroke-width="{STROKE}" stroke-linecap="round" stroke-linejoin="round" '
       f'd="M{CHEVRON[0][0]},{CHEVRON[0][1]} L{CHEVRON[1][0]},{CHEVRON[1][1]} L{CHEVRON[2][0]},{CHEVRON[2][1]}"/>'
       f'<path fill="#FF9F0A" d="{cursor_rect()}"/></g></svg>\n')
for f in ("art/icon.svg", "docs/img/icon.svg"):
    open(f, "w").write(svg)

# The head alone on a transparent ground, the prompt as holes: the mark in the app (LogoHead). The view box is the box of the
# head (x 31 to 77, y 23.5 to 80), so the height sets the size and the width follows (46 : 56.5).
logo = ('<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by art/icon.py. Do not edit. -->\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:width="22.8dp" android:height="28dp" android:viewportWidth="46" android:viewportHeight="56.5">\n'
        '  <group android:translateX="-31" android:translateY="-23.5">\n'
        f'{cut.replace("#FFFFFFFF", "#FF000000")}  </group>\n</vector>\n')
open(RES + "logo_head_cut.xml", "w").write(logo)
