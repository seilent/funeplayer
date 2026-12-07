#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"

[ $# -le 1 ] || { echo "usage: tools/third-party.sh [<download dir>]" >&2; exit 2; }
fo=engine/funeos/player/audio
tree=engine/third_party
out=engine/.third_party.new
tmp=$(mktemp -d)
trap 'rm -rf "${tmp:?}" "${out:?}"' EXIT
dl=${1:-$tmp/dl}
mkdir -p "$dl" "$tmp/src"

mp3_sha=997b7ee18de6e6b81e2a83f1ea9fc62aef25c62b28d48db95635f49e65de0a2f
mac_ver=13.46
mac_url=https://monkeysaudio.com/files/MAC_1346_SDK.zip
mac_sha=17359c36099b7e1000da40306905f027088ac798fed1cb5e2405c33aaa030f83
usb_ver=1.0.30
usb_url=https://github.com/libusb/libusb/releases/download/v1.0.30/libusb-1.0.30.tar.bz2
usb_sha=fea36f34f9156400209595e300840767ab1a385ede1dc7ee893015aea9c6dbaf

rev=$(sed -n 's/^dr_rev=\([0-9a-f]*\)$/\1/p' "$fo/build.sh")
[ -n "$rev" ] || { echo "third-party: no dr_rev in $fo/build.sh" >&2; exit 1; }

pin() {
    local line
    line=$(grep -E "^[[:space:]]*\"$1" "$fo/build.sh" || true)
    [ "$(printf '%s\n' "$line" | grep -c .)" -eq 1 ] || { echo "third-party: no single $1 pin in $fo/build.sh" >&2; exit 1; }
    line=${line//\$dr_rev/$rev}
    line=${line#*\"}
    echo "${line%\"*}"
}

get() {
    local url=$1 sha=$2 f
    f=$dl/${url##*/}
    if ! { [ -f "$f" ] && echo "$sha  $f" | sha256sum -c --status; }; then
        curl -sSfL --retry 4 --retry-all-errors -o "$f.part" "$url" ||
            curl -sSfL --http1.1 --retry 4 --retry-all-errors -o "$f.part" "$url"
        echo "$sha  $f.part" | sha256sum -c --status || { echo "third-party: sha256 mismatch for $url" >&2; exit 1; }
        mv "$f.part" "$f"
    fi
    got=$f
}

fetch() {
    local p name url sha
    p=$(pin "$1")
    read -r name url sha <<< "$p"
    get "$url" "$sha"
    pinned=$name
}

unpack() {
    fetch "$1"
    tar -C "$tmp/src" -xf "$got"
    [ -d "$tmp/src/$pinned" ] || { echo "third-party: $got has no $pinned" >&2; exit 1; }
    src=$tmp/src/$pinned
    dst=$out/$pinned
}

keep() {
    mkdir -p "$dst"
    {
        (cd "$src" && find . -name '*.h' -type f | sed 's|^\./||')
        printf '%s\n' "$@"
    } | sort -u > "$tmp/keep"
    (cd "$src" && xargs -a "$tmp/keep" cp --parents -t "$root/$dst")
}

sources() {
    printf '%s\n' "$@" > "$dst/SOURCES"
}

mk_list() {
    sed -n "/^$2 = /,/^\$/p" "$1" | grep -o '[A-Za-z0-9_/]*\.c'
}

rm -rf "${out:?}"

dst=$out/dr_libs-$rev
mkdir -p "$dst"
fetch dr_flac.h
cp "$got" "$dst/dr_flac.h"
fetch dr_wav.h
cp "$got" "$dst/dr_wav.h"
get "https://raw.githubusercontent.com/mackron/dr_libs/$rev/dr_mp3.h" "$mp3_sha"
cp "$got" "$dst/dr_mp3.h"

unpack alac-
alac=(codec/ALACDecoder.cpp codec/ALACBitUtilities.c codec/ag_dec.c codec/dp_dec.c codec/matrix_dec.c codec/EndianPortable.c)
keep LICENSE "${alac[@]}"
sed -i -e 's/numSamples |= BitBufferRead( bits, 16 );/&\n\t\t\t\t\tRequireAction( numSamples <= mConfig.frameLength, status = kALAC_ParamError; goto Exit; );/' \
    -e 's/^ \* Copyright (c) 2011 Apple Inc\. All rights reserved\.$/&\n * Changed by seilent: numSamples is checked against the frame length./' \
    "$dst/codec/ALACDecoder.cpp"
[ "$(grep -c 'RequireAction( numSamples <= mConfig.frameLength' "$dst/codec/ALACDecoder.cpp")" -eq 2 ] ||
    { echo "third-party: ALACDecoder.cpp patch failed" >&2; exit 1; }
[ "$(grep -c '^ \* Changed by seilent: numSamples is checked against the frame length\.$' "$dst/codec/ALACDecoder.cpp")" -eq 1 ] ||
    { echo "third-party: ALACDecoder.cpp change notice failed" >&2; exit 1; }
sources "${alac[@]}"

unpack libogg-
keep COPYING src/bitwise.c src/framing.c
sed -e 's/@INCLUDE_INTTYPES_H@/0/; s/@INCLUDE_STDINT_H@/1/; s/@INCLUDE_SYS_TYPES_H@/1/' \
    -e 's/@SIZE16@/short/; s/@USIZE16@/unsigned short/; s/@SIZE32@/int/; s/@USIZE32@/unsigned int/' \
    -e 's/@SIZE64@/long long/; s/@USIZE64@/unsigned long long/' \
    "$src/include/ogg/config_types.h.in" > "$dst/include/ogg/config_types.h"
sources src/bitwise.c src/framing.c

unpack tremor-
tremor=(vorbisfile.c mdct.c block.c window.c synthesis.c info.c floor1.c floor0.c res012.c mapping0.c registry.c codebook.c
    sharedbook.c)
keep COPYING "${tremor[@]}"
patch --fuzz=0 --batch --forward --no-backup-if-mismatch -s -r - -o "$tmp/vorbisfile.c" "$src/vorbisfile.c" \
    < "$fo/patches/tremor-rescale64.patch" || { echo "third-party: tremor-rescale64.patch does not apply" >&2; exit 1; }
cp "$tmp/vorbisfile.c" "$dst/vorbisfile.c"
sources "${tremor[@]}"

unpack opus-
mapfile -t opus < <(mk_list "$src/opus_sources.mk" OPUS_SOURCES; mk_list "$src/silk_sources.mk" SILK_SOURCES
    mk_list "$src/silk_sources.mk" SILK_SOURCES_FIXED; mk_list "$src/celt_sources.mk" CELT_SOURCES)
keep COPYING "${opus[@]}"
sources "${opus[@]}"

unpack opusfile-
keep COPYING src/info.c src/internal.c src/opusfile.c src/stream.c
sources src/info.c src/internal.c src/opusfile.c src/stream.c

get "$mac_url" "$mac_sha"
src=$tmp/src/mac
dst=$out/MAC_SDK-$mac_ver
mkdir -p "$src" "$dst"
unzip -q "$got" -d "$src"
mac=(Source/Shared/BufferIO.cpp Source/Shared/CharacterHelper.cpp Source/Shared/CircleBuffer.cpp Source/Shared/CPUFeatures.cpp
    Source/Shared/CRC.cpp Source/Shared/GlobalFunctions.cpp Source/Shared/MemoryIO.cpp Source/Shared/Semaphore.cpp
    Source/Shared/Thread.cpp Source/Shared/WholeFileIO.cpp Source/Shared/StdLibFileIO.cpp Source/MACLib/APECompress.cpp
    Source/MACLib/APECompressCore.cpp Source/MACLib/APECompressCreate.cpp Source/MACLib/APEDecompress.cpp
    Source/MACLib/APEDecompressCore.cpp Source/MACLib/APEHeader.cpp Source/MACLib/APEInfo.cpp Source/MACLib/APELink.cpp
    Source/MACLib/APETag.cpp Source/MACLib/BitArray.cpp Source/MACLib/FloatTransform.cpp Source/MACLib/MACLib.cpp
    Source/MACLib/MACProgressHelper.cpp Source/MACLib/MD5.cpp Source/MACLib/NewPredictor.cpp Source/MACLib/NNFilter.cpp
    Source/MACLib/NNFilterGeneric.cpp Source/MACLib/Prepare.cpp Source/MACLib/UnBitArray.cpp
    Source/MACLib/UnBitArrayBase.cpp Source/MACLib/WAVInputSource.cpp Source/MACLib/Interim.cpp
    Source/MACLib/Old/NewPredictorOld.cpp Source/MACLib/Old/AntiPredictorOld.cpp
    Source/MACLib/Old/AntiPredictorExtraHighOld.cpp Source/MACLib/Old/AntiPredictorFastOld.cpp
    Source/MACLib/Old/AntiPredictorHighOld.cpp Source/MACLib/Old/AntiPredictorNormalOld.cpp
    Source/MACLib/Old/APEDecompressCoreOld.cpp Source/MACLib/Old/APEDecompressOld.cpp Source/MACLib/Old/UnBitArrayOld.cpp
    Source/MACLib/Old/UnMACOld.cpp)
mac_simd=(Source/MACLib/NNFilterSSE2.cpp Source/MACLib/NNFilterSSE4.1.cpp Source/MACLib/NNFilterAVX2.cpp
    Source/MACLib/NNFilterAVX512.cpp Source/MACLib/NNFilterNeon.cpp)
{
    (cd "$src" && find Source/Shared Source/MACLib -name '*.h' -type f)
    printf '%s\n' License.txt "${mac[@]}" "${mac_simd[@]}"
} | sort -u > "$tmp/keep"
(cd "$src" && xargs -d '\n' -a "$tmp/keep" cp --parents -t "$root/$dst")
sources "${mac[@]}"

get "$usb_url" "$usb_sha"
src=$tmp/src/libusb-$usb_ver
dst=$out/libusb-$usb_ver
tar -C "$tmp/src" -xjf "$got"
[ -d "$src" ] || { echo "third-party: $got has no libusb-$usb_ver" >&2; exit 1; }
mkdir -p "$dst"
usb=(libusb/core.c libusb/descriptor.c libusb/hotplug.c libusb/io.c libusb/sync.c libusb/strerror.c libusb/os/linux_usbfs.c
    libusb/os/events_posix.c libusb/os/threads_posix.c libusb/os/linux_netlink.c)
{
    (cd "$src" && find libusb -name '*.h' -type f)
    printf '%s\n' COPYING android/config.h "${usb[@]}"
} | sort -u > "$tmp/keep"
(cd "$src" && xargs -d '\n' -a "$tmp/keep" cp --parents -t "$root/$dst")
sources "${usb[@]}"

(cd "$out" && find . -type f | sed 's|^\./||' | sort | xargs sha256sum) > "$tmp/SHA256SUMS"
mv "$tmp/SHA256SUMS" "$out/SHA256SUMS"
tools/pins.sh "$fo" tools/third-party.sh > "$out/PINS"
rm -rf "${tree:?}"
mv "$out" "$tree"
echo "third-party: wrote $tree ($(wc -l < "$tree/SHA256SUMS") files)"
