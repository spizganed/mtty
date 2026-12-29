#!/usr/bin/env python3
"""A program that does not read its input stops nobody else. Usage: test.py [mtty-ptyhost]. Runs a host on a socket of its own in a temp folder."""
import json, os, resource, shutil, socket, struct, subprocess, sys, tempfile, time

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


def status(pid, key):  # KB
    return int(open("/proc/%d/status" % pid).read().split(key + ":")[1].split()[0])


def limits():
    """The memory and the odd input of the host. Each part has a host of its own: its memory counts."""
    def until(c, sid, text):
        end = time.time() + 60
        while time.time() < end:
            got = "".join(c.req("screen", id=sid)["lines"])
            if text in got:
                return got
            time.sleep(0.1)
        raise AssertionError((sid, text, got))

    def part(test, *wrap, **popen):
        d = tempfile.mkdtemp()
        h = subprocess.Popen([*wrap, HOST, d + "/s"], **popen)
        try:
            for i in range(100):
                try:
                    c = Conn(d + "/s")
                    break
                except OSError:  # no socket yet, or it does not listen yet
                    assert i < 99 and h.poll() is None, "the host did not start"
                    time.sleep(0.05)
            c.req("hello")
            test(c, h.pid, d + "/s")
        finally:
            h.kill()
            h.wait()
            shutil.rmtree(d, ignore_errors=True)

    def queue(c, pid, path):
        c.req("spawn", id="late", file="sh", args=["-c", "stty raw -echo; printf ready; sleep 1; head -c 4000000 | wc -c; sleep 60"])
        until(c, "late", "ready")
        r0 = status(pid, "VmRSS")
        c.data("late", b"x" * 4000000)
        until(c, "late", "4000000")
        assert status(pid, "VmRSS") - r0 < 2500, (r0, status(pid, "VmRSS"))
        print("an input queue that drained frees its memory")

    def history(c, pid, path):
        code = "l = ('e' + chr(769) * 8) * 1000\nfor i in range(5000): print(l)\nprint('the end')"
        c.req("spawn", id="wide", cols=1000, rows=24, file="python3", args=["-c", "import time\n" + code + "\ntime.sleep(60)"])
        until(c, "wide", "the end")
        assert status(pid, "VmRSS") < 150000, status(pid, "VmRSS")  # 490 MB with no byte limit
        c.req("spawn", id="lines", file="sh", args=["-c", "seq 6000; sleep 60"])
        until(c, "lines", "6000")
        assert c.req("screen", id="lines")["history"] >= 4800  # ordinary lines keep their count (libghostty cuts whole pages)
        assert c.req("screen", id="lines", **{"from": 2147483647, "to": 2147483647})["lines"] == []
        print("the history has a byte limit, a range outside it is empty")

    def reply(c, pid, path):
        code = ("import os, time, tty\ntty.setraw(0)\nprint('ready', flush=True)\ntime.sleep(1)\nprint('\\x1b[c', end='', flush=True)\n"
                "time.sleep(0.5)\nd = b''\nwhile not d[100000:].endswith(b'c'): d += os.read(0, 65536)\nprint('got the reply')\ntime.sleep(60)")
        c.req("spawn", id="query", file="python3", args=["-c", code])
        until(c, "query", "ready")
        c.data("query", b"x" * 100000)
        until(c, "query", "got the reply")
        print("the answer to a query waits behind unread input")

    def huge(c, pid, path):
        size = status(pid, "VmSize")
        lim = (size + 100000) * 1024  # room for the 64 MB of the input, not for the copy
        part(starved, preexec_fn=lambda: resource.setrlimit(resource.RLIMIT_AS, (lim, lim)))

    def starved(c, pid, path):
        try:
            c.frame(b"J", b" " * 60000000)
            assert c.s.recv(1) == b""
        except (BrokenPipeError, ConnectionResetError):
            pass
        assert Conn(path).req("hello")["op"] == "hello"
        print("no memory for a frame: that client goes, the host stays")

    def queued(c, pid, sid, sleep):
        c.req("spawn", id=sid, file="sh", args=["-c", "stty raw -echo; printf ready; exec sleep " + sleep])
        until(c, sid, "ready")
        r0 = status(pid, "VmRSS")
        c.data(sid, b"x" * 4000000)
        c.req("list")
        return r0

    def replaced(c, pid, path):
        r0 = queued(c, pid, "swap", "60")
        c.req("spawn", id="swap", replace=True, file="sleep", args=["60"])
        assert status(pid, "VmRSS") - r0 < 2500, (r0, status(pid, "VmRSS"))
        print("a replace frees the input queue")

    def ended(c, pid, path):
        r0 = queued(c, pid, "quit", "1")
        while not [x for x in c.req("list")["list"] if x["id"] == "quit" and x["exit"]]:
            time.sleep(0.05)
        assert status(pid, "VmRSS") - r0 < 2500, (r0, status(pid, "VmRSS"))
        print("an exit frees the input queue")

    def scarce(c, pid, path):
        # Each limit makes another allocation the one that fails: input, copy, string, environment, answer.
        # Built in the test of one frame: a fork of a test that holds them is slow and large.
        big = lambda: "x" * 30000000
        frames = [lambda: {"op": "x", "a": big()}, lambda: {"op": "spawn", "id": "big", "file": "true", "env": {"A": big()}},
                  lambda: {"op": "detach", "id": big()}, lambda: {"op": "x", "a": [0] * 3000000}]
        size = status(pid, "VmSize")  # a host with no session; the limit is set at its start
        for room in (20, 50, 80, 110, 140, 170):
            lim = (size + room * 1024) * 1024
            for m in frames:
                def one(c, pid, path, m=m):
                    c.req("spawn", id="keep", file="sleep", args=["60"])
                    other = Conn(path)
                    try:
                        other.frame(b"J", json.dumps({"rid": 1, **m()}).encode())
                        other.req("hello")
                    except (AssertionError, BrokenPipeError, ConnectionResetError):
                        pass  # it lost its connection
                    assert [x["id"] for x in c.req("list")["list"] if x["id"] == "keep" and not x["exit"]], (room, m()["op"])
                part(one, "prlimit", "--as=%d" % lim)  # set by a small process: python does not start under it
        print("no memory at any step: the host and the sessions stay")

    for test in (queue, replaced, ended, history, reply, huge, scarce):
        part(test)


limits()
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
    a.req("spawn", id="mask", file="grep", args=["SigBlk", "/proc/self/status"])
    time.sleep(0.5)
    line = a.req("screen", id="mask")["lines"][0]
    assert int(line.split()[1], 16) & 1 << 16 == 0, line  # SIGCHLD
    a.req("spawn", id="end", file="sleep", args=["0.3"])
    a.req("attach", id="end")
    a.events.clear()
    while not [e for e in a.events if e["op"] == "exit" and e["id"] == "end"]:
        a.events.append(a.read())
    wakes = lambda: int(open("/proc/%d/status" % p.pid).read().split("\nvoluntary_ctxt_switches:")[1].split()[0])
    time.sleep(0.3)
    w = wakes()
    time.sleep(3)
    assert wakes() - w <= 1, wakes() - w
    print("an exit arrives by itself, an idle host sleeps")
    a.req("spawn", id="bytes", file="sh", args=["-c", r"sleep 0.3; printf '\033]9;bad\377\300\257 caf\303\251\007'; sleep 60"])
    a.events.clear()
    while not [e for e in a.events if e["op"] == "notify"]:
        a.events.append(a.read())  # read() fails on a frame that is not UTF-8
    body = [e for e in a.events if e["op"] == "notify"][0]["body"]
    assert body == "bad\ufffd\ufffd\ufffd caf\u00e9", repr(body)
    print("bytes that are not UTF-8: a valid frame")
    a.req("spawn", id="marks", file="sh", args=["-c", r"printf '\033]133;C\007out\n\033]133;D;0\007\033[?1049h'; sleep 1; printf '\033[?1049l'; sleep 60"])
    time.sleep(0.4)
    m = a.req("commands", id="marks")["list"]
    assert m[0]["start"] is None and m[0]["end"] is None and m[0]["exit"] == 0, m
    time.sleep(1.2)
    m = a.req("commands", id="marks")["list"]
    assert m[0]["start"] == 0 and m[0]["end"] == 1, m
    print("marks: not on the alternate screen")
    rss = lambda: int(open("/proc/%d/status" % p.pid).read().split("VmRSS:")[1].split()[0])
    def again():
        a.req("spawn", id="again", file="sh", args=["-c", "stty raw -echo; exec sleep 60"])
        time.sleep(0.2)
        a.data("again", b"x" * 4000000)
        a.req("kill", id="again", signal="SIGKILL")
        while [x for x in a.req("list")["list"] if x["id"] == "again" and not x.get("exit")]:
            time.sleep(0.02)
    again()
    r0 = rss()
    for _ in range(8):
        again()
    assert rss() - r0 < 12000, (r0, rss())  # KB; a leak keeps 4 MB of each round
    print("a spawn over an ended session frees its input queue")
    for i in ("stuck", "mask", "bytes", "marks"):
        a.req("kill", id=i, signal="SIGKILL")
    for n in range(40):
        path = "%s/r%d" % (d, n)
        hosts = [subprocess.Popen([HOST, path]) for _ in range(6)]
        time.sleep(0.15)
        up = [h for h in hosts if h.poll() is None]
        for h in up:
            h.kill()
        for h in hosts:
            h.wait()
        assert len(up) == 1, (n, len(up))
    print("hosts that start together: one stays")
    a.req("kill", id="modes", signal="SIGKILL")
    a.req("kill", id="ok", signal="SIGKILL")
    end = time.time() + 5
    while a.req("quit")["op"] == "error":  # refused while a session lives: the kill takes a moment
        assert time.time() < end, "quit refused"
        time.sleep(0.05)
    p.wait(5)
    print("ok")
finally:
    if p.poll() is None:
        p.kill()
    shutil.rmtree(d, ignore_errors=True)
