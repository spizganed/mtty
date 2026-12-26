"""Reads a uiautomator dump on stdin and prints what the commands need.

find.py tap "label" [n]   ($FIND_PKG: only nodes of this app, not of a bubble or an alert over it) prints the centre "x y" of the n-th node (default the first) whose text or content-desc equals the label
                      No such label: the same one in another case. With $FIND_PART=1 also the one label that contains it.
find.py near "label"  prints the labels close to it, then the texts of the screen
find.py steps         stdin holds the lines of pp run: prints line number, count, text and arguments of each, with a NUL after each
find.py has "text"    exit 0 when the text or content-desc of a node contains the text (as texts and tap see it)
find.py texts [re]    prints each visible text, one per line (only those that match, any case)
"""
import difflib
import html
import os
import re
import shlex
import sys

mode = sys.argv[1]
arg = sys.argv[2] if len(sys.argv) > 2 else ""
if mode == "steps":
    KNOWN = set("open texts tap hold xy tapxy wait settle go type key shot swipe scroll fling find front audit expect sleep perf compare".split())
    out = []
    for at, line in enumerate(sys.stdin.read().splitlines(), 1):
        try:
            args = shlex.split(line, comments=True)
        except ValueError as e:
            sys.exit(f"pp run: line {at}: {e}: {line.strip()}")
        if args[:1] == ["pp"]:
            args = args[1:]
        if not args:
            continue
        name = args[1] if args[0] == "try" and len(args) > 1 else args[0]
        if name not in KNOWN:  # before the first step runs: a typo must not leave half a run on the phone
            sys.exit(f"pp run: line {at}: {name} is not a step of a run: {line.strip()}")
        out += [str(at), str(len(args)), line.strip(), *args]
    if not out:
        sys.exit("pp run: no steps: give them on stdin or in a file")
    sys.stdout.write("".join(a + "\0" for a in out))
    sys.exit()

xml = sys.stdin.read()
nodes = []
for n in re.finditer(r"<node [^>]*>", xml):
    s = n.group(0)
    # uiautomator quotes a value with ' when it holds a ". Was: only "...", so a JSON error text was not seen.
    t = re.search(r""" text=(?:"([^"]*)"|'([^']*)')""", s)
    d = re.search(r"""content-desc=(?:"([^"]*)"|'([^']*)')""", s)
    p = re.search(r' package="([^"]*)"', s)
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', s)
    val = lambda m: html.unescape(m.group(1) if m.group(1) is not None else m.group(2)) if m else ""
    nodes.append((val(t), val(d), b.groups() if b else None, p.group(1) if p else ""))

def lines(pattern=""):
    for text, desc, *_ in nodes:
        t = (text or desc).replace("\n", " / ")
        if t and re.search(pattern, t, re.I):
            print(t[:100])


if mode == "tap":
    pkg = os.environ.get("FIND_PKG")
    nth = int(sys.argv[3]) if len(sys.argv) > 3 else 1
    mine = [n for n in nodes if n[2] and (not pkg or n[3] == pkg)]
    low = arg.casefold()
    hits = [n for n in mine if arg in n[:2]]
    if not hits and low:
        names = {t for n in mine for t in n[:2] if t.casefold() == low}
        if not names and os.environ.get("FIND_PART") and len(arg) > 2:
            names = {t for n in mine for t in n[:2] if low in t.casefold()}
        if len(names) == 1:
            name = names.pop()
            hits = [n for n in mine if name in n[:2]]
            if os.environ.get("FIND_PART") and len(hits) >= nth:
                print(f'pp: took "{name[:100]}" for "{arg}"', file=sys.stderr)
    if len(hits) >= nth:
        x1, y1, x2, y2 = map(int, hits[nth - 1][2])
        print((x1 + x2) // 2, (y1 + y2) // 2)
elif mode == "near":
    low = {t.casefold(): t for n in nodes for t in n[:2] if t}
    close = [low[c] for c in low if arg and arg.casefold() in c] + [low[c] for c in difflib.get_close_matches(arg.casefold(), low, 5, 0.6)]
    if close:
        print("close: " + ", ".join(f'"{c[:60]}"' for c in dict.fromkeys(close[:6])))
    print("the screen shows:")
    lines()
elif mode == "has":
    # Was: the text only, so pp wait missed a node that pp texts lists by its description (a search field).
    sys.exit(0 if any(arg in text or arg in desc for text, desc, *_ in nodes) else 1)
elif mode == "texts":
    lines(arg)
