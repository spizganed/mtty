import os, sys, unittest
from unittest.mock import MagicMock
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
for m in ('Xlib', 'Xlib.protocol', 'Xlib.ext'):  # the test needs no X server
    sys.modules[m] = MagicMock()
from fb import SpareKeys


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


if __name__ == '__main__':
    unittest.main()
