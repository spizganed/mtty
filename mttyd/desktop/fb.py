#!/usr/bin/env python3
"""The desktop link of mtty: the guest half of the fast picture path (docs/DESKTOP.md).

Xvfb keeps the screen in a memory-mapped file (-fbdir). The app maps the same file and draws it. This helper tells the
app which areas changed (XDamage) and what the pointer looks like (XFixes), and it takes the input of the app (XTest).

One client at a time on 127.0.0.1:PORT. The client sends the secret of ~/.config/mtty/desktop-token first (fbauth.py);
a connection with a wrong secret is closed. Little-endian binary messages, each starts with one type byte.
To the app:   D x y w h (4 x u16): an area changed.
              C w h hx hy (4 x u16), n (u8), name (n bytes, may be empty), w*h ARGB (u32 each): the pointer shape.
              P n (u32), n bytes UTF-8: a program in X copied this text (CLIPBOARD; a highlight in X, PRIMARY, does not go to Android).
From the app: M x y (2 x u16): the pointer moves to x, y.
              B button (u8) down (u8): a mouse button. 4 and 5 are the wheel.
              K keysym (u32) down (u8): a key.
              P n (u32), n bytes UTF-8: the Android clipboard. The helper owns CLIPBOARD and PRIMARY and gives this text to X programs.
"""
import os, select, socket, struct, sys, time
from Xlib import X, XK, Xatom, display
from Xlib.protocol import event
from Xlib.ext import damage, xfixes, xtest
import fbauth

PORT = int(os.environ.get('MTTY_FB_PORT', '5903'))
# Areas wait this long, so that a burst of drawing gives one message, not hundreds.
COALESCE = 0.008
# The largest clipboard text in one X property. The helper does no INCR transfer.
CLIP_MAX = 1 << 20


class SpareKeys:
    """Keysyms that no key has, on the keycodes with no keysym. Each sign gets the keycode that waited longest: an X program that
    reads its key event late still finds the sign there, not the next one. `put(code, sym)` changes the map."""
    def __init__(self, codes, put):
        self.codes = {c: None for c in codes}  # keycode -> keysym, the one used longest ago first
        self.put = put

    def code(self, sym):
        code = next((c for c, s in self.codes.items() if s == sym), None)
        if code is None:
            code = next(iter(self.codes))
            self.put(code, sym)
        del self.codes[code]
        self.codes[code] = sym  # now the newest
        return code


class Held:
    """The keys and the buttons that the client holds down in X. They go up when it goes: else they stay pressed for good."""
    def __init__(self, fake, shift):
        self.fake, self.shift = fake, shift  # fake(event type, keycode or button)
        self.keys, self.buttons = {}, set()  # keysym -> (keycode, with Shift)
        self.shifted = False  # Shift is down in X: a repeated key does not press it again

    def key(self, sym, down, keycode_for):
        if down:
            code, sh = self.keys[sym] = keycode_for(sym)
            if sh and not self.shifted:
                self.fake(X.KeyPress, self.shift)
                self.shifted = True
            self.fake(X.KeyPress, code)
        else:
            code, sh = self.keys.pop(sym, None) or keycode_for(sym)
            self.fake(X.KeyRelease, code)
            # Shift stays down while another key needs it, and while the client holds it itself.
            if sh and not any(c == self.shift or s for c, s in self.keys.values()):
                self.fake(X.KeyRelease, self.shift)
                self.shifted = False
        if code == self.shift:
            self.shifted = bool(down)

    def button(self, b, down):
        (self.buttons.add if down else self.buttons.discard)(b)
        self.fake(X.ButtonPress if down else X.ButtonRelease, b)

    def release(self):
        for sym in list(self.keys):
            self.key(sym, False, None)
        for b in list(self.buttons):
            self.button(b, False)


def copied(win, prop, incr):
    """The message for the text that a program in X copied, None for no text or a text over CLIP_MAX (the app ends the link)."""
    # No more than CLIP_MAX is read: get_full_property would take a property of any size.
    p = win.get_property(prop, X.AnyPropertyType, 0, CLIP_MAX // 4 + 1)  # in units of 4 bytes
    if not p or p.property_type == incr or p.format != 8 or p.bytes_after:
        return None
    v = p.value if isinstance(p.value, bytes) else p.value.encode()
    return b'P' + struct.pack('<I', len(v)) + v if len(v) <= CLIP_MAX else None


def main():
    try:
        token = fbauth.read_token()
    except (OSError, ValueError) as e:
        sys.exit(f'mtty-fb: no secret, so no start: {e}')
    d = display.Display(os.environ.get('DISPLAY', ':2'))
    root = d.screen().root
    for ext in ('DAMAGE', 'XFIXES', 'XTEST'):
        if not d.has_extension(ext):
            sys.exit(f'mtty-fb: the X server has no {ext}')
    d.xfixes_query_version()
    d.damage_query_version()
    root.damage_create(damage.DamageReportRawRectangles)
    d.xfixes_select_cursor_input(root, xfixes.XFixesDisplayCursorNotifyMask)
    # Xvfb draws the pointer into the screen file. The app draws its own, with no delay: hide the one of X.
    root.xfixes_hide_cursor()
    lo, hi = d.display.info.min_keycode, d.display.info.max_keycode
    # The clipboard: a hidden window owns CLIPBOARD for the Android text, and XFixes tells when another program copies.
    win = root.create_window(0, 0, 1, 1, 0, X.CopyFromParent)
    CLIPBOARD, UTF8, TARGETS, TEXT, PROP, INCR = (d.intern_atom(n) for n in
        ('CLIPBOARD', 'UTF8_STRING', 'TARGETS', 'TEXT', 'MTTY_CLIP', 'INCR'))
    PRIMARY = Xatom.PRIMARY
    d.xfixes_select_selection_input(root, CLIPBOARD, xfixes.XFixesSetSelectionOwnerNotifyMask)
    clip = b''  # the Android text that the helper gives to X programs
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(('127.0.0.1', PORT))
    srv.listen(1)
    print(f'mtty-fb: listening on {PORT}', flush=True)
    conn = None
    buf = bytearray()
    pos = 0
    pending = {}  # connections that wait for their login: socket -> Login
    box = None  # the union of the changed areas that wait: [x0, y0, x1, y1]
    due = 0.0
    spare = None  # SpareKeys, made for the first sign that no key has

    def drop():
        nonlocal conn
        if conn is None:
            return
        conn.close()
        conn = None
        held.release()
        d.flush()

    def send(b):
        if conn is None:
            return
        try:
            conn.sendall(b)
        except OSError:
            drop()

    def send_cursor():
        try:
            c = d.xfixes_get_cursor_image(root)
        except Exception:
            return
        name = b''  # python-xlib has no XFixesGetCursorName: the app reads the shape
        pixels = struct.pack(f'<{len(c.cursor_image)}I', *[p & 0xffffffff for p in c.cursor_image])
        send(b'C' + struct.pack('<4HB', c.width, c.height, c.xhot, c.yhot, len(name)) + name + pixels)

    def put_key(code, sym):
        d.change_keyboard_mapping(code, [(sym, sym)])
        d.sync()

    def keycode_for(sym):
        """The keycode and whether Shift is needed. A keysym that no key has goes on a spare keycode."""
        nonlocal spare
        for code, index in d.keysym_to_keycodes(sym):
            if index in (0, 1) and not (spare and code in spare.codes):
                return code, index == 1
        if spare is None:
            m = d.get_keyboard_mapping(lo, hi - lo + 1)
            spare = SpareKeys([lo + i for i, syms in enumerate(m) if not any(syms)] or [hi], put_key)
        return spare.code(sym), False

    held = Held(lambda kind, code: xtest.fake_input(d, kind, code), d.keysym_to_keycode(XK.XK_Shift_L))

    while True:
        timeout = max(0.0, due - time.monotonic()) if box else None
        if pending:
            timeout = 0.5 if timeout is None else min(timeout, 0.5)
        fds = [d.fileno(), srv] + ([conn] if conn else []) + list(pending)
        r, _, _ = select.select(fds, [], [], timeout)
        for p in [p for p, lg in pending.items() if lg.expired()]:
            del pending[p]
            p.close()
        if srv in r:
            c, _ = srv.accept()
            if len(pending) >= fbauth.MAX_PENDING:
                c.close()
            else:
                pending[c] = fbauth.Login(token)
        for p in [p for p in pending if p in r]:
            try:
                data = p.recv(4096)
            except OSError:
                data = b''
            state, rest = pending[p].feed(data) if data else ('bad', b'')
            if state == 'wait':
                continue
            del pending[p]
            if state == 'bad':
                p.close()
                continue
            # A logged-in client replaces the old one. A probe that sends no secret never reaches this point.
            drop()
            conn = p
            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            conn.settimeout(10)  # an app that reads nothing must not hold this one thread: send() drops it
            buf = bytearray(rest)
            pos = 0
            g = root.get_geometry()
            box = [0, 0, g.width, g.height]
            due = time.monotonic()
            send_cursor()
            r = [x for x in r if x is not conn]  # its data was read for the login
        if conn and (conn in r or pos < len(buf)):  # buf: bytes that came with the secret
            data = None
            if conn in r:
                try:
                    data = conn.recv(65536)
                except OSError:
                    data = b''
            if data == b'':
                drop()
                buf.clear()
                pos = 0
            else:
                if data:
                    buf.extend(data)
                n_buf = len(buf)
                while pos < n_buf:
                    avail = n_buf - pos
                    t = buf[pos]
                    if t == 77 and avail >= 5:  # 'M'
                        x, y = struct.unpack_from('<2H', buf, pos + 1); pos += 5
                        xtest.fake_input(d, X.MotionNotify, x=x, y=y)
                    elif t == 82 and avail >= 5:  # 'R'
                        # Relative motion (a game camera): the pointer moves by (dx, dy), not to a place.
                        dx, dy = struct.unpack_from('<2h', buf, pos + 1); pos += 5
                        xtest.fake_input(d, X.MotionNotify, 1, x=dx, y=dy)
                    elif t == 66 and avail >= 3:  # 'B'
                        b, down = buf[pos + 1], buf[pos + 2]; pos += 3
                        held.button(b, down)
                    elif t == 75 and avail >= 6:  # 'K'
                        sym, = struct.unpack_from('<I', buf, pos + 1); down = buf[pos + 5]; pos += 6
                        held.key(sym, down, keycode_for)
                    elif t == 80 and avail >= 5:  # 'P'
                        n, = struct.unpack_from('<I', buf, pos + 1)
                        if n > CLIP_MAX:  # a text no X program could take: a bad peer, so end the link
                            drop()
                            buf.clear()
                            pos = 0
                            break
                        if avail < 5 + n:
                            break
                        clip = bytes(buf[pos + 5:pos + 5 + n]); pos += 5 + n
                        # PRIMARY too: Shift+Insert and a middle click paste the Android text in terminals.
                        win.set_selection_owner(CLIPBOARD, X.CurrentTime)
                        win.set_selection_owner(PRIMARY, X.CurrentTime)
                    elif t in (77, 82, 66, 75, 80):
                        break  # wait for the rest of the message
                    else:
                        buf.clear()  # unknown: drop it
                        pos = 0
                        break
                if pos >= len(buf):
                    buf.clear()
                    pos = 0
                elif pos > 4096:
                    del buf[:pos]
                    pos = 0
                d.flush()
        while d.pending_events():
            e = d.next_event()
            # By name: python-xlib makes the event classes at run time, so isinstance does not match them.
            kind = type(e).__name__
            if kind == 'DamageNotify':
                a = e.area
                sc = d.screen()
                sw, sh = sc.width_in_pixels, sc.height_in_pixels
                # A window off the screen reports negative or too large areas: clamp, or struct.pack('<4H') fails.
                x0, y0 = max(0, min(sw, a.x)), max(0, min(sh, a.y))
                x1, y1 = max(0, min(sw, a.x + a.width)), max(0, min(sh, a.y + a.height))
                if x1 <= x0 or y1 <= y0:
                    continue
                if box:
                    box = [min(box[0], x0), min(box[1], y0), max(box[2], x1), max(box[3], y1)]
                else:
                    box, due = [x0, y0, x1, y1], time.monotonic() + COALESCE
            elif kind == 'DisplayCursorNotify':
                send_cursor()
            # python-xlib gives the windows of events as objects: compare their ids.
            elif kind == 'SetSelectionOwnerNotify' and getattr(e.owner, 'id', e.owner) not in (0, win.id):
                win.convert_selection(CLIPBOARD, UTF8, PROP, e.timestamp)
            elif kind == 'SelectionNotify' and getattr(e.requestor, 'id', e.requestor) == win.id and e.property:
                msg = copied(win, PROP, INCR)
                win.delete_property(PROP)
                if msg:
                    send(msg)
            elif kind == 'SelectionRequest':
                prop = e.property or e.target  # an old client gives no property: use the target
                if e.target == TARGETS:
                    e.requestor.change_property(prop, Xatom.ATOM, 32, [TARGETS, UTF8, Xatom.STRING, TEXT])
                elif e.target in (UTF8, Xatom.STRING, TEXT) and len(clip) <= CLIP_MAX:
                    e.requestor.change_property(prop, e.target, 8, clip)
                else:
                    prop = 0  # refused
                e.requestor.send_event(event.SelectionNotify(time=e.time, requestor=e.requestor, selection=e.selection,
                                                             target=e.target, property=prop))
                d.flush()
        if box and time.monotonic() >= due:
            x0, y0, x1, y1 = box
            send(b'D' + struct.pack('<4H', x0, y0, x1 - x0, y1 - y0))
            box = None


if __name__ == '__main__':
    main()
