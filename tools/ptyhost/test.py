#!/usr/bin/env python3
"""A program that does not read its input stops nobody else. Usage: test.py [mtty-ptyhost]. Runs a host on a socket of its own in a temp folder."""
import json, os, shutil, socket, struct, subprocess, sys, tempfile, time

HOST = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../mttyd/prebuilt/mtty-ptyhost")


class Conn:
    def __init__(self, path):
        self.s = socket.socket(socket.AF_UNIX)
        self.s.connect(path)
        self.s.settimeout(5)
        self.buf, self.rid, self.events, self.out = b"", 0, [], b""

    def frame(self, kind, p):
        self.s.sendall(kind + struct.pack(">I", len(p)) + p)

    def data(self, sid, b):
        self.frame(b"D", bytes([len(sid)]) + sid.encode() + b)

    def read(self):
        while len(self.buf) < 5 or len(self.buf) < 5 + struct.unpack(">I", self.buf[1:5])[0]:
            b = self.s.recv(65536)
            assert b, "the host closed the connection"
            self.buf += b
        n = struct.unpack(">I", self.buf[1:5])[0]
        k, p, self.buf = self.buf[:1], self.buf[5:5 + n], self.buf[5 + n:]
        if k == b"D":
            self.out += p[1 + p[0]:]
            return {}
        return json.loads(p)

    def req(self, op, **kw):
        self.rid += 1
        self.frame(b"J", json.dumps({"op": op, "rid": self.rid, **kw}).encode())
        while True:
            m = self.read()
            if m.get("rid") == self.rid:
                return m
            if m:
                self.events.append(m)


d = tempfile.mkdtemp()
sock = d + "/s"
p = subprocess.Popen([HOST, sock])
try:
    for _ in range(100):
        if os.path.exists(sock):
            break
        time.sleep(0.05)
    a = Conn(sock)
    print("version", a.req("hello")["version"])
    a.req("spawn", id="stuck", file="sh", args=["-c", "stty raw -echo; exec sleep 60"])
    a.req("spawn", id="ok", file="sh", args=["-c", "stty raw -echo; head -c 1000000 | cksum; sleep 60"])
    a.req("attach", id="ok")
    time.sleep(0.5)
    a.data("stuck", b"x" * 200000)
    assert not [e for e in a.events if e["op"] == "error"]
    a.req("list")
    print("a stuck program: the host answers")
    for _ in range(3):
        a.data("stuck", b"x" * 2000000)
    a.req("list")
    e = [e for e in a.events if e["op"] == "error"]
    assert e and e[0]["id"] == "stuck" and e[0]["dropped"] > 0, a.events
    print("a full queue: error event, the connection goes on")
    big = bytes(i * 7 % 251 for i in range(1000000))
    a.data("ok", big)
    want = subprocess.run(["cksum"], input=big, capture_output=True).stdout.split()[0]
    end = time.time() + 15
    while want not in a.out and time.time() < end:
        a.req("list")
        time.sleep(0.05)
    assert want in a.out, a.out[-200:]
    print("1 MB to a program that reads: whole and in order")
    a.req("kill", id="stuck", signal="SIGKILL")
    end = time.time() + 5
    while time.time() < end and [x for x in a.req("list")["list"] if x["id"] == "stuck" and not x.get("exit")]:
        time.sleep(0.05)
    assert time.time() < end, "kill did not arrive"
    print("kill arrives")
    a.req("spawn", id="modes", file="sh", args=["-c", r"printf 'first\n\033[?1049h\033[?1000;1006;2004h\033[>1u\033[31mold'; sleep 60"])
    time.sleep(0.5)
    assert a.req("screen", id="modes")["alternate"]
    a.out = b""
    a.req("attach", id="modes")
    a.req("spawn", id="modes", replace=True, file="sh", args=["-c", "printf new; sleep 60"])
    time.sleep(0.5)
    s = a.req("screen", id="modes", styled=True)
    text = json.dumps(s)
    assert not s["alternate"] and "first" in text and "new" in text and "old" not in text and "[31m" not in text, s
    assert b"\x1b[?1049l" in a.out, a.out
    a.out = b""
    Conn(sock).req("list")
    b = Conn(sock)
    b.req("attach", id="modes")
    b.req("list")
    assert b"1000h" not in b.out and b"2004h" not in b.out and b"new" in b.out, b.out
    print("replace: the new program starts with clean modes, the history stays")
    a.req("kill", id="modes", signal="SIGKILL")
    a.req("kill", id="ok", signal="SIGKILL")
    while a.req("quit")["op"] == "error":  # refused while a session lives: the kill takes a moment
        assert time.time() < end, "quit refused"
        time.sleep(0.05)
    p.wait(5)
    print("ok")
finally:
    if p.poll() is None:
        p.kill()
    shutil.rmtree(d, ignore_errors=True)
