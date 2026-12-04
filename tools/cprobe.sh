#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"
if [[ ${GATE_TMP:-} != /?* ]]; then
    echo "cprobe: set GATE_TMP, the absolute dir each run makes its tmp dir under" >&2
    exit 2
fi
mkdir -p "$GATE_TMP"
tmp=$(mktemp -d "$GATE_TMP/cprobe.XXXX")
trap 'rm -rf "${tmp:?}"' EXIT
cmake -G Ninja -S engine -B "$tmp/build" -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++ \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_EXPORT_COMPILE_COMMANDS=ON > "$tmp/configure.txt"
python3 - "$tmp/build/compile_commands.json" "$tmp" <<'PY'
import json
import os
import shlex
import subprocess
import sys

entries = json.load(open(sys.argv[1]))
hits = [e for e in entries if e["file"].endswith("/src/bitwise.c") and "/libogg-" in e["file"]]
if len(hits) != 1:
    print("cprobe: want one compile line for libogg src/bitwise.c, found %d" % len(hits))
    sys.exit(1)
e = hits[0]
argv = shlex.split(e["command"]) if "command" in e else e["arguments"]
line, skip = [], 0
for a in argv:
    if skip:
        skip -= 1
        continue
    if a in ("-o", "-c", "-MT", "-MF", "-MQ"):
        skip = 1
        continue
    if a in ("-MD", "-MMD"):
        continue
    line.append(a)
print("cprobe: the compile line of %s less its object, source and depfile:" % e["file"])
print(" ".join(shlex.quote(a) for a in line))
probes = [
    ("plain", 0, "int f(void) { return 0; }\n"),
    ("date-time", 1, "const char *f(void) { return __DATE__; }\n"),
    ("implicit-function-declaration", 1, "int f(void) { return g(); }\n"),
    ("implicit-int", 1, "f(void) { return 0; }\n"),
    ("int-conversion", 1, "int *p = 5;\n"),
    ("incompatible-pointer-types", 1, "void f(int *p) { char *q = p; (void)q; }\n"),
    ("incompatible-function-pointer-types", 1, "int g(int); void (*h)(void) = g;\n"),
]
bad = 0
for name, want_fail, text in probes:
    src = os.path.join(sys.argv[2], name + ".c")
    with open(src, "w") as f:
        f.write(text)
    r = subprocess.run(line + ["-fsyntax-only", "-x", "c", src], cwd=e["directory"], capture_output=True,
                       text=True)
    ok = (r.returncode != 0) == bool(want_fail)
    bad += not ok
    verdict = "ok" if ok else "MISS"
    print("cprobe: %s rc %d, want %s: %s" % (name, r.returncode, "an error" if want_fail else "0", verdict))
    if not ok and r.stderr:
        print(r.stderr.strip())
sys.exit(1 if bad else 0)
PY
