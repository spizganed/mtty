"""The login of the desktop helper (docs/DESKTOP.md): a client must send the secret before any other byte.

The app writes a random secret into ~/.config/mtty/desktop-token (mode 600) at each start of the desktop. Another app on
the phone can reach 127.0.0.1 but cannot read that file, so it cannot send input to the desktop.
"""
import hmac, os, time

# A client that does not finish its login in this time is dropped.
LOGIN_SECONDS = 3.0
# The most connections that wait for a login at one time.
MAX_PENDING = 8


def token_path():
    return os.environ.get('MTTY_FB_TOKEN_FILE') or os.path.expanduser('~/.config/mtty/desktop-token')


def read_token(path=None):
    """The secret as bytes. It raises when the file is missing or empty: the helper must not run with no secret."""
    with open(path or token_path(), 'rb') as f:
        t = f.read().strip()
    if len(t) < 16:
        raise ValueError('the desktop token is missing or too short')
    return t


class Login:
    """One connection that waits for its login. [feed] takes the bytes that arrive."""

    def __init__(self, token, now=time.monotonic):
        self.token = token
        self.buf = b''
        self.now = now
        self.deadline = now() + LOGIN_SECONDS

    def expired(self):
        return self.now() > self.deadline

    def feed(self, data):
        """Returns (state, rest): 'wait', 'ok' (rest holds the bytes after the secret) or 'bad'."""
        self.buf += data
        n = len(self.token)
        if len(self.buf) < n:
            # A wrong start fails at once: no wait for the rest.
            return ('wait', b'') if hmac.compare_digest(self.buf, self.token[:len(self.buf)]) else ('bad', b'')
        if hmac.compare_digest(self.buf[:n], self.token):
            return 'ok', self.buf[n:]
        return 'bad', b''
