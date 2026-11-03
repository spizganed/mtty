#!/usr/bin/env python3
"""The desktop link of MeowTTY: the guest half of the fast picture path (docs/DESKTOP.md).

Xvfb keeps the screen in a memory-mapped file (-fbdir). The app maps the same file and draws it. This helper tells the
app which areas changed (XDamage) and what the pointer looks like (XFixes), and it takes the input of the app (XTest).

One client at a time on 127.0.0.1:PORT. Little-endian binary messages, each starts with one type byte.
To the app:   D x y w h (4 x u16): an area changed.
              C w h hx hy (4 x u16), n (u8), name (n bytes, may be empty), w*h ARGB (u32 each): the pointer shape.
From the app: M x y (2 x u16): the pointer moves to x, y.
              B button (u8) down (u8): a mouse button. 4 and 5 are the wheel.
              K keysym (u32) down (u8): a key.
"""
import os, select, socket, struct, sys, time
from Xlib import X, XK, display
from Xlib.ext import damage, xfixes, xtest

PORT = int(os.environ.get('MEOWTTY_FB_PORT', '5903'))
# Areas wait this long, so that a burst of drawing gives one message, not hundreds.
COALESCE = 0.008


def main():
    d = display.Display(os.environ.get('DISPLAY', ':2'))
    root = d.screen().root
    for ext in ('DAMAGE', 'XFIXES', 'XTEST'):
        if not d.has_extension(ext):
            sys.exit(f'meowtty-fb: the X server has no {ext}')
    d.xfixes_query_version()
    d.damage_query_version()
    root.damage_create(damage.DamageReportRawRectangles)
    d.xfixes_select_cursor_input(root, xfixes.XFixesDisplayCursorNotifyMask)
    # Xvfb draws the pointer into the screen file. The app draws its own, with no delay: hide the one of X.
    root.xfixes_hide_cursor()
    lo, hi = d.display.info.min_keycode, d.display.info.max_keycode
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(('127.0.0.1', PORT))
    srv.listen(1)
    print(f'meowtty-fb: listening on {PORT}', flush=True)
    conn = None
    buf = b''
    box = None  # the union of the changed areas that wait: [x0, y0, x1, y1]
    due = 0.0
    spare = None  # a keycode with no keysym: the helper puts an unknown keysym on it

    def send(b):
        nonlocal conn
        if conn is None:
            return
        try:
            conn.sendall(b)
        except OSError:
            conn.close()
            conn = None

    def send_cursor():
        try:
            c = d.xfixes_get_cursor_image(root)
        except Exception:
            return
        name = b''  # python-xlib has no XFixesGetCursorName: the app reads the shape
        pixels = struct.pack(f'<{len(c.cursor_image)}I', *[p & 0xffffffff for p in c.cursor_image])
        send(b'C' + struct.pack('<4HB', c.width, c.height, c.xhot, c.yhot, len(name)) + name + pixels)

    def keycode_for(sym):
        """The keycode and whether Shift is needed. A keysym that no key has goes on a spare keycode."""
        nonlocal spare
        for code, index in d.keysym_to_keycodes(sym):
            if index in (0, 1):
                return code, index == 1
        if spare is None:
            m = d.get_keyboard_mapping(lo, hi - lo + 1)
            spare = next((lo + i for i, syms in enumerate(m) if not any(syms)), hi)
        d.change_keyboard_mapping(spare, [(sym, sym)])
        d.sync()
        return spare, False

    shift = d.keysym_to_keycode(XK.XK_Shift_L)
    down_with_shift = {}

    while True:
        timeout = max(0.0, due - time.monotonic()) if box else None
        fds = [d.fileno(), srv] + ([conn] if conn else [])
        r, _, _ = select.select(fds, [], [], timeout)
        if srv in r:
            if conn:
                conn.close()
            conn, _ = srv.accept()
            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            buf = b''
            g = root.get_geometry()
            box = [0, 0, g.width, g.height]
            due = time.monotonic()
            send_cursor()
        if conn and conn in r:
            try:
                data = conn.recv(65536)
            except OSError:
                data = b''
            if not data:
                conn.close()
                conn = None
            else:
                buf += data
                while buf:
                    t = buf[0:1]
                    if t == b'M' and len(buf) >= 5:
                        x, y = struct.unpack_from('<2H', buf, 1); buf = buf[5:]
                        xtest.fake_input(d, X.MotionNotify, x=x, y=y)
                    elif t == b'B' and len(buf) >= 3:
                        b, down = buf[1], buf[2]; buf = buf[3:]
                        xtest.fake_input(d, X.ButtonPress if down else X.ButtonRelease, b)
                    elif t == b'K' and len(buf) >= 6:
                        sym, = struct.unpack_from('<I', buf, 1); down = buf[5]; buf = buf[6:]
                        if down:
                            code, sh = keycode_for(sym)
                            down_with_shift[sym] = (code, sh)
                            if sh:
                                xtest.fake_input(d, X.KeyPress, shift)
                            xtest.fake_input(d, X.KeyPress, code)
                        else:
                            code, sh = down_with_shift.pop(sym, (None, False))
                            if code is None:
                                code, sh = keycode_for(sym)
                            xtest.fake_input(d, X.KeyRelease, code)
                            if sh:
                                xtest.fake_input(d, X.KeyRelease, shift)
                    elif t in (b'M', b'B', b'K'):
                        break  # wait for the rest of the message
                    else:
                        buf = b''  # unknown: drop it
                d.flush()
        while d.pending_events():
            e = d.next_event()
            # By name: python-xlib makes the event classes at run time, so isinstance does not match them.
            kind = type(e).__name__
            if kind == 'DamageNotify':
                a = e.area
                x0, y0, x1, y1 = a.x, a.y, a.x + a.width, a.y + a.height
                if box:
                    box = [min(box[0], x0), min(box[1], y0), max(box[2], x1), max(box[3], y1)]
                else:
                    box, due = [x0, y0, x1, y1], time.monotonic() + COALESCE
            elif kind == 'DisplayCursorNotify':
                send_cursor()
        if box and time.monotonic() >= due:
            x0, y0, x1, y1 = box
            send(b'D' + struct.pack('<4H', x0, y0, x1 - x0, y1 - y0))
            box = None


if __name__ == '__main__':
    main()
