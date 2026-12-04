#!/usr/bin/env python3
import argparse
import math
import os
import re
import struct
import sys
import tempfile

import numpy as np

FIXTURE_EXT = {"flac", "wav", "aiff", "aifc", "caf", "m4a", "aac", "mp3", "ogg", "opus", "ape", "dsf", "dff"}
RAW_EXT = {"s16", "s32"}
SEEK_FRAMES = 20000
JOIN = 2048
FULL = {"S16": 32768.0, "S24": 8388608.0, "S32": 2147483648.0}
SAF_MODES = ("dec", "dec+any", "gap")


def db(v):
    return 20 * math.log10(max(v, 1e-12))


def compare(a, b, full, ch, lo=0, hi=None):
    frames = min(len(a), len(b)) // ch
    hi = frames if hi is None else min(hi, frames)
    a = np.asarray(a, dtype=np.float64).reshape(-1, ch)
    b = np.asarray(b, dtype=np.float64).reshape(-1, ch)
    start, stop = max(lo, 3), hi - 3
    best, best_lag, rms0, max0 = 1e300, 0, 0.0, 0.0
    for lag in range(-3, 4):
        if stop > start:
            d = (a[start:stop] - b[start + lag:stop + lag]) / full
            n = d.size
            rms = math.sqrt(float(np.dot(d.ravel(), d.ravel())) / n)
            mx = float(np.abs(d).max())
        else:
            rms, mx = 0.0, 0.0
        if lag == 0:
            rms0, max0 = rms, mx
        if rms < best:
            best, best_lag = rms, lag
    return rms0, max0, best_lag


def to_out(v, src_bits, out):
    v = np.asarray(v, dtype=np.int64)
    if src_bits == 16:
        return v if out == "S16" else v * 256 if out == "S24" else v * 65536
    if out == "S16":
        return np.clip((v + 0x8000) >> 16, -32768, 32767)
    return v >> 8 if out == "S24" else v


class Miss(Exception):
    pass


class Case:
    def __init__(self, line_no, tokens):
        self.line = line_no
        self.name, self.mode, files, self.target = tokens[0], tokens[1], tokens[2], tokens[3]
        self.files = [] if files == "-" else files.split("+")
        self.cls, self.close, self.count, rest = parse_class(tokens[4:])
        self.expect = None
        if self.cls == ["refuse"]:
            m = re.match(r'"([^"]+)"\s*(.*)$', " ".join(rest))
            if m:
                self.expect, rest = m.group(1), m.group(2).split()
        self.reason = " ".join(rest)


def parse_class(t):
    cls, close, count, i = [], None, None, 0
    while i < len(t):
        w = t[i]
        if w in ("exact", "refuse", "device", "aux") and not cls:
            cls.append(w)
            i += 1
            break
        if w == "count" and count is None and i + 1 < len(t) and t[i + 1] in ("lame", "dsd"):
            count = t[i + 1]
            cls.append("count")
            i += 2
            continue
        if w == "close" and close is None and i + 2 < len(t):
            try:
                close = (float(t[i + 1]), None if t[i + 2] == "-" else float(t[i + 2]))
            except ValueError:
                break
            cls.append("close")
            i += 3
            continue
        break
    return cls, close, count, t[i:]


def read_cases(path):
    cases, errors = [], []
    with open(path) as f:
        for n, line in enumerate(f, 1):
            t = line.split()
            if not t or t[0].startswith("#"):
                continue
            if len(t) < 5:
                errors.append("cases.txt:%d: want <name> <mode> <files> <target> <class> [<reason>]" % n)
                continue
            c = Case(n, t)
            if not c.cls:
                errors.append("cases.txt:%d: %s: no class" % (n, c.name))
            elif c.cls[0] != "exact" and not c.reason:
                errors.append("cases.txt:%d: %s: class %s with no reason" % (n, c.name, " ".join(t[4:])))
            elif c.cls[0] == "refuse" and not c.expect:
                errors.append("cases.txt:%d: %s: refuse with no expected error in double quotes" % (n, c.name))
            cases.append(c)
    return cases, errors


def frames_of(mode):
    m = re.fullmatch(r"(seek|seekself):(\d+)", mode)
    return (m.group(1), int(m.group(2))) if m else (None, None)


def valid_mode(c):
    if c.cls and c.cls[0] == "aux":
        return c.mode == "-" and not c.files
    if c.mode in ("dec", "dec+any", "eng16", "eng24", "eng32") or frames_of(c.mode)[0]:
        return len(c.files) == 1
    if c.mode == "gap":
        return len(c.files) == 2
    return False


def raw(path):
    ext = path.rsplit(".", 1)[-1]
    data = open(path, "rb").read()
    if ext == "s16":
        return np.frombuffer(data, dtype="<i2").astype(np.int64), 16
    if ext == "s32":
        return np.frombuffer(data, dtype="<i4").astype(np.int64), 32
    raise Miss("target %s is not s16 or s32" % path)


def read_len(fix, name):
    with open(os.path.join(fix, name + ".len")) as f:
        return int(f.read().strip())


def target_samples(fix, target, ch):
    if "+" in target:
        parts = [target_samples(fix, t, ch) for t in target.split("+")]
        if len({p[1] for p in parts}) != 1:
            raise Miss("join %s mixes containers" % target)
        return np.concatenate([p[0] for p in parts]), parts[0][1], len(parts[0][0]) // ch
    name, _, part = target.partition("@")
    v, bits = raw(os.path.join(fix, name))
    if not part:
        return v, bits, None
    m = re.fullmatch(r"(part\d+)([ab])", part)
    if not m:
        raise Miss("slice %s is not @part<rate>a or @part<rate>b" % target)
    a = read_len(fix, m.group(1) + "a")
    if m.group(2) == "a":
        return v[:a * ch], bits, None
    b = read_len(fix, m.group(1) + "b")
    return v[a * ch:(a + b) * ch], bits, None


def read_fmt(path):
    with open(path) as f:
        return dict(kv.split("=", 1) for kv in f.read().split())


def load(d, name):
    base = os.path.join(d, name)
    if os.path.exists(base + ".fail"):
        return {"fail": open(base + ".fail").read().strip()}
    if not os.path.exists(base + ".fmt") or not os.path.exists(base + ".pcm"):
        return None
    fmt = read_fmt(base + ".fmt")
    dt = "<i2" if fmt["bytes"] == "2" else "<i4"
    pcm = np.frombuffer(open(base + ".pcm", "rb").read(), dtype=dt).astype(np.int64)
    return {"fmt": fmt, "pcm": pcm}


def same_files(a, b, name):
    for ext in (".pcm", ".fmt", ".fail"):
        pa, pb = os.path.join(a, name + ext), os.path.join(b, name + ext)
        if os.path.exists(pa) != os.path.exists(pb):
            return "%s present on one side only" % ext
        if os.path.exists(pa):
            x, y = open(pa, "rb").read(), open(pb, "rb").read()
            if x != y:
                if ext == ".pcm":
                    n = min(len(x), len(y))
                    k = next((i for i in range(n) if x[i] != y[i]), n)
                    return "%s differs at byte %d (%d and %d bytes)" % (ext, k, len(x), len(y))
                return "%s differs" % ext
    if not any(os.path.exists(os.path.join(a, name + e)) for e in (".pcm", ".fail")):
        return "no dump"
    return None


def first_diff(got, want, ch):
    n = min(len(got), len(want))
    idx = np.nonzero(got[:n] != want[:n])[0]
    if len(idx):
        return int(idx[0]) // ch
    return n // ch


def lame_frames(path):
    b = open(path, "rb").read()
    o = 0
    if b[:3] == b"ID3" and len(b) >= 10:
        o = 10 + ((b[6] & 0x7f) << 21 | (b[7] & 0x7f) << 14 | (b[8] & 0x7f) << 7 | (b[9] & 0x7f))
        if b[5] & 0x10:
            o += 10
    if len(b) < o + 64 or b[o] != 0xff or (b[o + 1] & 0xe0) != 0xe0:
        raise Miss("no MPEG frame header at byte %d" % o)
    h = b[o:]
    mpeg1 = (h[1] >> 3) & 1
    mono = (h[3] >> 6) == 3
    side = (17 if mono else 32) if mpeg1 else (9 if mono else 17)
    q = 4 + side
    if h[q:q + 4] not in (b"Xing", b"Info"):
        raise Miss("no Xing or Info frame")
    flags = struct.unpack(">I", h[q + 4:q + 8])[0]
    r = q + 8
    if not flags & 1:
        raise Miss("Xing frame without a frame count")
    frames = struct.unpack(">I", h[r:r + 4])[0]
    r += 4
    r += 4 if flags & 2 else 0
    r += 100 if flags & 4 else 0
    r += 4 if flags & 8 else 0
    delay = h[r + 21] << 4 | h[r + 22] >> 4
    pad = (h[r + 22] & 0x0f) << 8 | h[r + 23]
    return frames * (1152 if mpeg1 else 576) - delay - pad, delay, pad


def dsd_bytes(path):
    b = open(path, "rb").read()
    if b[:4] == b"DSD ":
        f = b[40:]
        channels, rate = struct.unpack("<II", f[12:20])
        samples = struct.unpack("<Q", f[24:32])[0]
        data_len = struct.unpack("<Q", b[84:92])[0] - 12
        return rate, min(samples // 8, data_len // channels)
    if b[:4] == b"FRM8":
        end = min(12 + struct.unpack(">Q", b[4:12])[0], len(b))
        pos, rate, channels = 16, 0, 0
        while pos + 12 <= end:
            cid, n = b[pos:pos + 4], struct.unpack(">Q", b[pos + 4:pos + 12])[0]
            body = pos + 12
            if cid == b"PROP":
                p = body + 4
                while p + 12 <= body + n:
                    sid, sn = b[p:p + 4], struct.unpack(">Q", b[p + 4:p + 12])[0]
                    if sid == b"FS  ":
                        rate = struct.unpack(">I", b[p + 12:p + 16])[0]
                    elif sid == b"CHNL":
                        channels = struct.unpack(">H", b[p + 12:p + 14])[0]
                    p += 12 + sn + (sn & 1)
            elif cid == b"DSD ":
                return rate, n // channels
            pos = body + n + (n & 1)
    raise Miss("no DSF or DFF header")


def dsd_frames(path, pcm_rate):
    rate, per_channel = dsd_bytes(path)
    for base in (2822400, 3072000):
        if rate % base == 0 and rate // base in (1, 2, 4, 8):
            top = 352800 if base == 2822400 else 384000
            if pcm_rate == 0 or top % pcm_rate:
                raise Miss("pcm rate %d is no decimation of %d" % (pcm_rate, top))
            return per_channel // ((rate // base) * (top // pcm_rate))
    raise Miss("dsd rate %d" % rate)


class Checker:
    def __init__(self, args, cases):
        self.fix = args.fix
        self.by_name = {c.name: c for c in cases}
        self.checks = []

    def check(self, ok, what):
        if not ok:
            self.checks.append(what)

    def side(self, c, d, side):
        dump = load(d, c.name)
        out = []
        if dump is None:
            raise Miss("%s: no dump" % side)
        if "fail" in dump:
            if c.cls[0] == "refuse":
                if dump["fail"] != c.expect:
                    raise Miss('%s: refused with "%s", want "%s"' % (side, dump["fail"], c.expect))
                return "%s refused (%s)" % (side, dump["fail"])
            raise Miss("%s: recorded failure: %s" % (side, dump["fail"]))
        if c.cls[0] == "refuse":
            raise Miss("%s: decoded, want a refusal" % side)
        fmt, got = dump["fmt"], dump["pcm"]
        ch = int(fmt["channels"])
        frames = int(fmt["frames"])
        kind, at = frames_of(c.mode)
        if len(got) != frames * ch:
            raise Miss("%s: %d samples for %d frames" % (side, len(got), frames))
        if c.mode in ("dec", "dec+any"):
            length = int(fmt["length"])
            self.check(length == 0 or length == frames, "%s: length() %d, %d frames decoded" % (side, length, frames))
        if c.mode.startswith("eng") or c.mode == "gap":
            want_starts = 2 if c.mode == "gap" else 1
            self.check(fmt["streams"] == "1", "%s: %s streams, want 1" % (side, fmt["streams"]))
            self.check(int(fmt["starts"]) == want_starts,
                       "%s: %s Started events, want %d" % (side, fmt["starts"], want_starts))
        if c.count == "lame":
            n, delay, pad = lame_frames(os.path.join(self.fix, c.files[0]))
            self.check(frames == n, "%s: count lame: %d frames decoded, LAME header %d" % (side, frames, n))
            self.check(int(fmt["length"]) == n,
                       "%s: count lame: length() %s, LAME header %d" % (side, fmt["length"], n))
            out.append("%s count %d (delay %d, padding %d)" % (side, n, delay, pad))
        if c.count == "dsd":
            n = dsd_frames(os.path.join(self.fix, c.files[0]), int(fmt["rate"]))
            self.check(frames == n,
                       "%s: count dsd: %d frames decoded, header %d at %s Hz" % (side, frames, n, fmt["rate"]))
            self.check(int(fmt["length"]) == n, "%s: count dsd: length() %s, header %d" % (side, fmt["length"], n))
            out.append("%s count %d at %s Hz" % (side, n, fmt["rate"]))
        if c.target == "-":
            if c.cls[0] == "exact" or c.close:
                raise Miss("%s: class %s needs a target" % (side, c.cls[0]))
            return "; ".join(out)
        if kind == "seekself":
            src = self.by_name.get(c.target)
            if src is None or src.mode != "dec":
                raise Miss("%s: seekself target %s is not a dec case" % (side, c.target))
            ref = load(d, src.name)
            if ref is None or "fail" in ref:
                raise Miss("%s: seekself target %s has no dump" % (side, src.name))
            want, bits, join = ref["pcm"], 16 if ref["fmt"]["bytes"] == "2" else 32, None
        else:
            want, bits, join = target_samples(self.fix, c.target, ch)
        if c.mode.startswith("eng") or c.mode == "gap":
            container = fmt["out"]
        else:
            container = "S16" if fmt["bytes"] == "2" else "S32"
        want = to_out(want, bits, container)
        if kind:
            if len(want) < (at + SEEK_FRAMES) * ch:
                raise Miss("%s: target %s ends before %d" % (side, c.target, at + SEEK_FRAMES))
            want = want[at * ch:(at + SEEK_FRAMES) * ch]
        if len(got) != len(want):
            self.check(False, "%s: %d frames, target %d" % (side, frames, len(want) // ch))
            return "; ".join(out)
        if c.cls[0] == "exact":
            if not np.array_equal(got, want):
                self.check(False, "%s: exact: first differing frame %d" % (side, first_diff(got, want, ch)))
            return "; ".join(out)
        if c.close:
            bound_rms, bound_abs = c.close
            rms, mx, lag = compare(got, want, FULL[container], ch)
            self.check(lag == 0, "%s: close: best lag %d" % (side, lag))
            if c.mode == "gap":
                if join is None:
                    raise Miss("%s: a lossy gap needs a joined target a+b" % side)
                for t in c.target.split("+"):
                    m = re.fullmatch(r"[a-z]+(\d+)([ab])\.s(16|32)", t)
                    if not m:
                        raise Miss("%s: no part length names the join part %s" % (side, t))
                    have = len(raw(os.path.join(self.fix, t))[0]) // ch
                    part = "part%s%s" % (m.group(1), m.group(2))
                    need = read_len(self.fix, part)
                    self.check(have == need, "%s: close: %s holds %d frames, %s.len %d" % (side, t, have, part, need))
                jr, jm, jl = compare(got, want, FULL[container], ch, join - JOIN, join + JOIN)
                self.check(jl == 0, "%s: close: join best lag %d" % (side, jl))
                self.check(db(rms) < bound_rms, "%s: close: rms %.1f dBFS, bound %g" % (side, db(rms), bound_rms))
                self.check(bound_abs is None or db(jm) < bound_abs,
                           "%s: close: join max abs %.1f dBFS, bound %s" % (side, db(jm), bound_abs))
                out.append("%s rms %.1f max %.1f join rms %.1f max %.1f dBFS" %
                           (side, db(rms), db(mx), db(jr), db(jm)))
            else:
                self.check(db(rms) < bound_rms, "%s: close: rms %.1f dBFS, bound %g" % (side, db(rms), bound_rms))
                self.check(bound_abs is None or db(mx) < bound_abs,
                           "%s: close: max abs %.1f dBFS, bound %s" % (side, db(mx), bound_abs))
                out.append("%s rms %.1f max %.1f dBFS" % (side, db(rms), db(mx)))
        return "; ".join(out)


def roles(fix, cases):
    misses = []
    names = set(os.listdir(fix))
    used, read, aux = set(), set(), set()
    for c in cases:
        if c.cls and c.cls[0] == "aux":
            aux.add(c.name)
            continue
        used.update(c.files)
        if c.target != "-" and frames_of(c.mode)[0] != "seekself":
            for t in c.target.split("+"):
                read.add(t.partition("@")[0])
    for n in sorted(names):
        ext = n.rsplit(".", 1)[-1] if "." in n else ""
        if ext in FIXTURE_EXT:
            ok = n in used or n in aux
        elif ext in RAW_EXT:
            ok = n in read or n in aux
        else:
            ok = n in aux
        if not ok:
            misses.append("%s: no role in cases.txt" % n)
    for n in sorted((used | read | aux) - names):
        misses.append("%s: named in cases.txt, not in the fixtures" % n)
    return misses


def self_check():
    rng = np.random.default_rng(20261113)
    ref = rng.integers(-32768, 32768, size=65536 * 2, dtype=np.int64)
    bad = []
    rms, mx, lag = compare(ref.copy(), ref, 32768.0, 2)
    if rms != 0 or lag != 0:
        bad.append("equal vectors: rms %g, best lag %d" % (rms, lag))
    one = ref.copy()
    one[2 * 30000 + 1] += 1 if one[2 * 30000 + 1] < 32767 else -1
    rms, mx, lag = compare(one, ref, 32768.0, 2)
    if abs(db(rms) + 141.48) > 0.005 or abs(db(mx) + 90.31) > 0.005 or lag != 0:
        bad.append("one LSB off: rms %.3f max %.3f dBFS, best lag %d" % (db(rms), db(mx), lag))
    late = np.concatenate([ref[:2], ref[:-2]])
    rms, mx, lag = compare(late, ref, 32768.0, 2)
    if lag != -1:
        bad.append("one frame late: best lag %d, want -1" % lag)
    with tempfile.TemporaryDirectory() as d:
        for n in ("x.mp3", "y.mp3"):
            open(os.path.join(d, n), "wb").close()
        miss = roles(d, [Case(1, ["x.mp3", "-", "-", "-", "aux", "a", "fixture", "with", "no", "reference", "decode"])])
        if miss != ["y.mp3: no role in cases.txt"]:
            bad.append("an aux fixture with no reference decode: %s" % "; ".join(miss))
    for b in bad:
        print("refcmp: self check FAIL %s" % b)
    if not bad:
        print("refcmp: self check ok")
    return 1 if bad else 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--self-check", action="store_true")
    ap.add_argument("--only")
    ap.add_argument("--cases")
    ap.add_argument("--fix")
    ap.add_argument("--v1")
    ap.add_argument("--android")
    ap.add_argument("--saf")
    ap.add_argument("--report")
    a = ap.parse_args()
    if a.self_check:
        return self_check()
    if not all((a.cases, a.fix, a.v1, a.android, a.saf, a.report)):
        ap.error("want --cases, --fix, --v1, --android, --saf and --report")
    pick = re.compile(a.only) if a.only else None
    cases, errors = read_cases(a.cases)
    lines = ["refcmp: %s" % e for e in errors]
    seen = set()
    for c in cases:
        if c.name in seen:
            lines.append("refcmp: cases.txt:%d: %s named twice" % (c.line, c.name))
        seen.add(c.name)
    bad = len(lines)
    if not pick:
        for m in roles(a.fix, cases):
            lines.append("refcmp: %s" % m)
            bad += 1
    chk = Checker(a, cases)
    counts = {"ok": 0, "MISS": 0, "device": 0, "aux": 0}
    picked = {c.name for c in cases if not pick or pick.search(c.name)}
    picked |= {c.target for c in cases if c.name in picked and frames_of(c.mode)[0] == "seekself"}
    for c in cases:
        if c.name not in picked:
            continue
        if not c.cls:
            continue
        if c.cls[0] in ("aux", "device"):
            counts[c.cls[0]] += 1
            lines.append("%s %s %s" % (c.name, c.cls[0], c.reason))
            continue
        chk.checks = []
        notes = []
        try:
            if not valid_mode(c):
                raise Miss("mode %s with files %s" % (c.mode, "+".join(c.files) or "-"))
            pair = same_files(a.v1, a.android, c.name)
            chk.check(pair is None, "pair: v1 and android differ: %s" % pair)
            for side, d in (("v1", a.v1), ("android", a.android)):
                note = chk.side(c, d, side)
                if note:
                    notes.append(note)
            if c.mode in SAF_MODES or frames_of(c.mode)[0]:
                s = same_files(a.android, a.saf, c.name)
                chk.check(s is None, "saf: path and saf: runs differ: %s" % s)
        except Miss as e:
            chk.checks.append(str(e))
        except (OSError, KeyError, ValueError, IndexError, struct.error) as e:
            name = "struct.error" if isinstance(e, struct.error) else type(e).__name__
            chk.checks.append("%s: %s" % (name, e))
        verdict = "MISS" if chk.checks else "ok"
        counts[verdict] += 1
        detail = "; ".join(chk.checks + notes)
        lines.append("%s %s %s%s" % (c.name, verdict, c.mode, " " + detail if detail else ""))
    summary = "refcmp: %d ok, %d missed, %d device, %d aux, %d cases.txt or role errors" % (
        counts["ok"], counts["MISS"], counts["device"], counts["aux"], bad)
    lines.append(summary)
    os.makedirs(os.path.dirname(os.path.abspath(a.report)), exist_ok=True)
    with open(a.report, "w") as f:
        f.write("\n".join(lines) + "\n")
    for line in lines:
        if " MISS " in line or line.startswith("refcmp: "):
            print(line)
    return 1 if counts["MISS"] or bad else 0


if __name__ == "__main__":
    sys.exit(main())
