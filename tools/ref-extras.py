#!/usr/bin/env python3
import os
import struct
import subprocess
import sys

import numpy as np

DSD_SECONDS = 2
DSD_BLOCK = 4096


def ff(*args):
    subprocess.run(["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y", *args], check=True)


def pcm_rates(fix):
    os.chdir(fix)
    ff("-f", "s16le", "-ar", "48000", "-ac", "2", "-i", "ref48.s16", "-c:a", "pcm_s16le", "w48.wav")
    ff("-i", "w48.wav", "-c:a", "flac", "f48.flac")
    for rate, tag in ((88200, "88"), (176400, "176")):
        ff("-f", "s32le", "-ar", "96000", "-ac", "2", "-i", "ref96.s32", "-af", "aresample=%d:resampler=soxr" % rate,
           "-c:a", "pcm_s24le", "w%s.wav" % tag)
        ff("-i", "w%s.wav" % tag, "-f", "s32le", "-c:a", "pcm_s32le", "ref%s.s32" % tag)
        ff("-i", "w%s.wav" % tag, "-c:a", "flac", "f%s.flac" % tag)


def sdm(x):
    bits = bytearray(len(x))
    i1 = i2 = 0.0
    y = -1.0
    for n, v in enumerate(x.tolist()):
        i1 += v - y
        i2 += i1 - y
        y = 1.0 if i2 >= 0 else -1.0
        bits[n] = y > 0
    return np.frombuffer(bytes(bits), dtype=np.uint8)


def dsd_bits(ref, factor):
    n = ref.shape[0]
    t = np.arange(n * factor, dtype=np.float64) / factor
    return [sdm(np.interp(t, np.arange(n), ref[:, c].astype(np.float64) / 65536.0)) for c in range(ref.shape[1])]


def write_dsf(path, chans, rate):
    data = [np.packbits(b, bitorder="little").tobytes() for b in chans]
    per = len(data[0])
    blocks = -(-per // DSD_BLOCK)
    pad = [d + b"\0" * (blocks * DSD_BLOCK - per) for d in data]
    body = b"".join(pad[c][k * DSD_BLOCK:(k + 1) * DSD_BLOCK] for k in range(blocks) for c in range(len(chans)))
    fmt = struct.pack("<4sQIIIIIIQII", b"fmt ", 52, 1, 0, 2, len(chans), rate, 1, per * 8, DSD_BLOCK, 0)
    total = 28 + len(fmt) + 12 + len(body)
    with open(path, "wb") as f:
        f.write(struct.pack("<4sQQQ", b"DSD ", 28, total, 0) + fmt)
        f.write(struct.pack("<4sQ", b"data", 12 + len(body)) + body)


def write_dff(path, chans, rate):
    data = [np.packbits(b, bitorder="big") for b in chans]
    body = np.stack(data, axis=1).tobytes()
    fver = struct.pack(">4sQI", b"FVER", 4, 0x01050000)
    fs = struct.pack(">4sQI", b"FS  ", 4, rate)
    chnl = struct.pack(">4sQH4s4s", b"CHNL", 10, len(chans), b"SLFT", b"SRGT")
    name = b"not compressed"
    cmpr = struct.pack(">4sQ4sB", b"CMPR", 5 + len(name), b"DSD ", len(name)) + name
    cmpr += b"\0" * (len(cmpr) & 1)
    prop = b"SND " + fs + chnl + cmpr
    form = b"DSD " + fver + struct.pack(">4sQ", b"PROP", len(prop)) + prop
    form += struct.pack(">4sQ", b"DSD ", len(body)) + body
    with open(path, "wb") as f:
        f.write(struct.pack(">4sQ", b"FRM8", len(form)) + form)


def dsd(fix):
    ref = np.fromfile(os.path.join(fix, "ref44.s16"), dtype="<i2").reshape(-1, 2)[:44100 * DSD_SECONDS]
    d64 = dsd_bits(ref, 64)
    write_dsf(os.path.join(fix, "d64.dsf"), d64, 2822400)
    write_dff(os.path.join(fix, "d64.dff"), d64, 2822400)
    write_dsf(os.path.join(fix, "d128.dsf"), dsd_bits(ref, 128), 5644800)


def main():
    if len(sys.argv) != 2 or not os.path.isdir(sys.argv[1]):
        print("usage: ref-extras.py <fix dir>", file=sys.stderr)
        return 2
    fix = os.path.abspath(sys.argv[1])
    pcm_rates(fix)
    dsd(fix)
    return 0


if __name__ == "__main__":
    sys.exit(main())
