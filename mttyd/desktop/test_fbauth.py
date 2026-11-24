import os, sys, tempfile, unittest
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fbauth

T = b'0123456789abcdef0123456789abcdef'


class LoginTest(unittest.TestCase):
    def test_right_secret(self):
        self.assertEqual(fbauth.Login(T).feed(T), ('ok', b''))

    def test_bytes_after_the_secret_are_kept(self):
        self.assertEqual(fbauth.Login(T).feed(T + b'M\x01\x00\x02\x00'), ('ok', b'M\x01\x00\x02\x00'))

    def test_secret_in_parts(self):
        lg = fbauth.Login(T)
        self.assertEqual(lg.feed(T[:10])[0], 'wait')
        self.assertEqual(lg.feed(T[10:] + b'x'), ('ok', b'x'))

    def test_wrong_secret(self):
        self.assertEqual(fbauth.Login(T).feed(b'x' * len(T))[0], 'bad')

    def test_wrong_start_fails_at_once(self):
        self.assertEqual(fbauth.Login(T).feed(b'M')[0], 'bad')

    def test_input_with_no_secret(self):
        self.assertEqual(fbauth.Login(T).feed(b'K\x41\x00\x00\x00\x01' + b'\x00' * 40)[0], 'bad')

    def test_expires(self):
        t = [0.0]
        lg = fbauth.Login(T, now=lambda: t[0])
        self.assertFalse(lg.expired())
        t[0] = fbauth.LOGIN_SECONDS + 0.1
        self.assertTrue(lg.expired())


class TokenFileTest(unittest.TestCase):
    def test_read(self):
        with tempfile.NamedTemporaryFile() as f:
            f.write(T + b'\n'); f.flush()
            self.assertEqual(fbauth.read_token(f.name), T)

    def test_missing_file(self):
        with self.assertRaises(OSError):
            fbauth.read_token('/nonexistent/desktop-token')

    def test_empty_file(self):
        with tempfile.NamedTemporaryFile() as f:
            with self.assertRaises(ValueError):
                fbauth.read_token(f.name)


if __name__ == '__main__':
    unittest.main()
