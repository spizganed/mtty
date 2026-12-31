"""Writes the mtty vector icon drawables: the white cat-ear terminal window with an orange prompt (>_).

Run from the repo root: python3 art/icon.py. The launcher icon, its monochrome layer, the splash screen, notification icon, in-app LogoHead, and SVGs all share the same mark.
"""
import re
import subprocess

# 108x108 adaptive-icon coordinates.
OUTLINE = (
    "M25.8,43.6 C25.8,36.2 26.8,29.6 28.6,25.8 "
    "C29.0,25.0 29.8,24.8 30.6,25.3 C34.8,28.1 38.2,31.6 40.8,35.8 "
    "L67.2,35.8 "
    "C69.8,31.6 73.2,28.1 77.4,25.3 C78.2,24.8 79.0,25.0 79.4,25.8 "
    "C81.2,29.6 82.2,36.2 82.2,43.6 "
    "L82.2,76.0 Q82.2,82.0 76.2,82.0 L31.8,82.0 Q25.8,82.0 25.8,76.0 Z"
)
BAR = "M25.8,43.6 L82.2,43.6"
CHEVRON = "M44.0,55.2 L51.0,62.2 L44.0,69.2"
CURSOR = "M55.0,69.5 L64.0,69.5"

WHITE = "#FFFFFFFF"
RES = "app/src/main/res/drawable/"


def stroked(path, color, width, fill=None):
    fill_attr = f' android:fillColor="{fill}"' if fill else ""
    return (
        f'    <path{fill_attr} android:strokeColor="{color}" android:strokeWidth="{width}" '
        f'android:strokeLineCap="round" android:strokeLineJoin="round" android:pathData="{path}" />\n'
    )


def vector(body, size=108, view=108):
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by art/icon.py. Do not edit. -->\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        f'    android:width="{size}dp" android:height="{size}dp" '
        f'android:viewportWidth="{view}" android:viewportHeight="{view}">\n'
        f"{body}</vector>\n"
    )


def mark_mono(color, stroke=3.2, prompt_stroke=3.4):
    return (
        stroked(OUTLINE, color, stroke)
        + stroked(BAR, color, stroke)
        + stroked(CHEVRON, color, prompt_stroke)
        + stroked(CURSOR, color, prompt_stroke)
    )


def fitted(body):
    """Inside the circle of 66 dp that every launcher mask shows: at full size a round mask cut the ears and the corners."""
    return f'  <group android:pivotX="54" android:pivotY="54" android:scaleX="0.82" android:scaleY="0.82">\n{body}  </group>\n'


# 1. Android 13+ themed/monochrome launcher icon layer.
open(RES + "ic_launcher_monochrome.xml", "w").write(vector(fitted(mark_mono("#FFFFFFFF"))))

# 2. The launcher foreground, the splash screen (Android 12+) and the About page.
splash_inner = (
    stroked(OUTLINE, WHITE, 3.2, fill="#FF000000")
    + stroked(BAR, WHITE, 3.2)
    + stroked(CHEVRON, "@color/icon_orange", 3.4)
    + stroked(CURSOR, "@color/icon_orange", 3.4)
)
open(RES + "splash_head.xml", "w").write(vector(fitted(splash_inner)))

# 3. Notification status-bar icon (24dp, monochrome white, bolder stroke for small size).
notify_body = (
    '  <group android:translateX="-7.25" android:translateY="-7.25" android:scaleX="0.356" android:scaleY="0.356">\n'
    f"{mark_mono('#FFFFFFFF', stroke=4.0, prompt_stroke=4.2)}  </group>\n"
)
open(RES + "ic_notify.xml", "w").write(vector(notify_body, size=24, view=24))

# 4. In-app mark (LogoHead), 1:1 square bounding box around the head (x 22..86, y 22..86 -> 64x64).
logo_body = (
    '  <group android:translateX="-22" android:translateY="-22">\n'
    f"{mark_mono('#FF000000', stroke=3.4, prompt_stroke=3.6)}  </group>\n"
)
open(RES + "logo_head_cut.xml", "w").write(vector(logo_body, size=24, view=64))

# 5. SVG icon for docs/art (1024px).
svg = (
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="1024" height="1024">'
    '<rect width="108" height="108" rx="24" fill="#000000"/>'
    f'<path d="{OUTLINE}" fill="#000000" stroke="#FFFFFF" stroke-width="3.2" stroke-linecap="round" stroke-linejoin="round"/>'
    f'<path d="{BAR}" fill="none" stroke="#FFFFFF" stroke-width="3.2" stroke-linecap="round"/>'
    f'<path d="{CHEVRON}" fill="none" stroke="#FF9F0A" stroke-width="3.4" stroke-linecap="round" stroke-linejoin="round"/>'
    f'<path d="{CURSOR}" fill="none" stroke="#FF9F0A" stroke-width="3.4" stroke-linecap="round"/>'
    "</svg>\n"
)
for path in ("art/icon.svg", "docs/img/icon.svg"):
    open(path, "w").write(svg)

subprocess.run(["rsvg-convert", "-w", "512", "docs/img/icon.svg", "-o", "docs/img/icon.png"], check=True)
# The icon of the tab of mtty Remote is in the page itself.
page = open("web/index.html").read()
data = "data:image/svg+xml," + svg.strip().replace("<", "%3C").replace(">", "%3E").replace("#", "%23").replace('"', "%22")
page, n = re.subn(r'(<link rel="icon" href=")[^"]*', lambda m: m[1] + data, page)
assert n == 1
open("web/index.html", "w").write(page)

print("written")
