import os, sys, unittest
from unittest.mock import MagicMock
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
for m in ('Xlib', 'Xlib.protocol', 'Xlib.ext'):  # the test needs no X server
    sys.modules[m] = MagicMock()
from fb import CLIP_MAX, Held, SpareKeys, X, copied


class SpareKeysTest(unittest.TestCase):
    def test_a_sign_keeps_its_key_while_the_next_ones_come(self):
        keymap = {}
        keys = SpareKeys([10, 11, 12], keymap.__setitem__)
        codes = [keys.code(s) for s in 'abab']
        self.assertEqual(codes, [10, 11, 10, 11])
        self.assertEqual(keymap, {10: 'a', 11: 'b'})
        # The third sign takes the free key, the fourth the key used longest ago.
        self.assertEqual([keys.code('c'), keys.code('d')], [12, 10])
        self.assertEqual(keymap, {10: 'd', 11: 'b', 12: 'c'})


class HeldTest(unittest.TestCase):
    def setUp(self):
        self.down = []  # what X holds
        def fake(kind, code):
            if kind in (X.KeyPress, X.ButtonPress):
                self.down.append(code)
            else:
                self.down = [c for c in self.down if c != code]
        self.held = Held(fake, 'shift')
        self.codes = {'A': (1, True), 'B': (2, True), 'c': (3, False), 'Shift': ('shift', False)}.get

    def test_what_a_client_holds_goes_up_when_it_goes(self):
        for sym in ('A', 'c'):
            self.held.key(sym, 1, self.codes)
        self.held.button(1, 1)
        self.held.release()
        self.assertEqual(self.down, [])

    def test_a_repeated_key_presses_shift_once(self):
        sent = []
        held = Held(lambda kind, code: sent.append((kind, code)), 'shift')
        for _ in range(10):
            held.key('A', 1, self.codes)
        self.assertEqual(sent.count((X.KeyPress, 'shift')), 1)
        # The client's own Shift went up: the next repeat needs it again.
        held.key('Shift', 1, self.codes)
        held.key('Shift', 0, self.codes)
        held.key('A', 0, self.codes)
        sent.clear()
        held.key('A', 1, self.codes)
        self.assertEqual(sent, [(X.KeyPress, 'shift'), (X.KeyPress, 1)])

    def test_shift_stays_while_a_key_needs_it(self):
        for held in ('B', 'Shift'):
            self.held.key(held, 1, self.codes)
            self.held.key('A', 1, self.codes)
            self.held.key('A', 0, self.codes)
            self.assertIn('shift', self.down)
            self.held.key(held, 0, self.codes)
            self.assertEqual(self.down, [])


class CopiedTest(unittest.TestCase):
    def test_a_text_over_the_limit_does_not_go_to_the_app(self):
        def window(n):
            def get_property(prop, kind, offset, longs):
                return MagicMock(format=8, value=b'x' * min(n, longs * 4), bytes_after=max(0, n - longs * 4), property_type='text')
            return MagicMock(get_property=get_property)
        self.assertEqual(len(copied(window(CLIP_MAX), 'p', 'incr')), 5 + CLIP_MAX)
        for n in (CLIP_MAX + 1, 8_000_000):
            self.assertIsNone(copied(window(n), 'p', 'incr'))


if __name__ == '__main__':
    unittest.main()
