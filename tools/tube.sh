#!/usr/bin/env bash
set -euo pipefail

if [ $# -ne 1 ]; then
    echo "usage: tools/tube.sh <out>" >&2
    exit 2
fi
out=$(realpath -m "$1")
cd "$(dirname "$0")/../engine"
e=$(pwd)
cxx=$(command -v c++ || command -v g++ || command -v clang++) || {
    echo "tube: no c++, g++ or clang++ on PATH" >&2
    exit 1
}
tmp=$(mktemp -d "${TMPDIR:-/tmp}/tube.XXXX")
trap 'rm -rf "${tmp:?}"' EXIT
def=("-I$e/android" "-DFD_BOARD_HEADER=\"board_android.h\"")
"$cxx" -std=c++17 -O2 -Wall -Wextra "-I$e/funeos/player/audio/src" "${def[@]}" -c \
    "$e/funeos/player/audio/tools/tubegen.cpp" -o "$tmp/tubegen.o"
"$cxx" -std=c++17 -O2 -Wall -fno-exceptions "${def[@]}" -c "$e/funeos/player/audio/src/eq.cpp" -o "$tmp/eq.o"
"$cxx" -o "$tmp/tubegen" "$tmp/tubegen.o" "$tmp/eq.o"
"$tmp/tubegen" > "$tmp/tube_tables.h"
mkdir -p "$(dirname "$out")"
mv "$tmp/tube_tables.h" "$out"
