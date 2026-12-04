#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"

if [ $# -eq 0 ]; then
    echo "usage: tools/gate.sh <leg>..." >&2
    exit 2
fi

ref_usage() {
    local sum path want got
    if [ -z "${REF_FIX:-}" ] || [ ! -f "$REF_FIX/SHA256SUMS" ] || [ ! -f "$REF_FIX/INPUTS" ]; then
        echo "gate: leg ref needs REF_FIX, a decoder fixtures dir sealed by engine/host/ref/PCM.sha256" >&2
        exit 2
    fi
    if [ ! -f engine/host/ref/PCM.sha256 ] || [ ! -f engine/TUBE.sha256 ]; then
        echo "gate: leg ref needs the pins engine/host/ref/PCM.sha256 and engine/TUBE.sha256" >&2
        exit 2
    fi
    if [ "$(cut -d' ' -f2 engine/TUBE.sha256)" != "$(cat engine/FUNEOS_FROM)" ]; then
        echo "gate: engine/TUBE.sha256 does not name engine/FUNEOS_FROM" >&2
        exit 2
    fi
    want=$(cut -d' ' -f1 engine/host/ref/PCM.sha256)
    got=$(sha256sum "$REF_FIX/SHA256SUMS" | cut -d' ' -f1)
    if [ "$got" != "$want" ]; then
        echo "gate: $REF_FIX/SHA256SUMS hashes to $got, engine/host/ref/PCM.sha256 pins $want" >&2
        exit 2
    fi
    while read -r sum path; do
        if [ ! -f "$path" ] || [ "$(sha256sum "$path" | cut -d' ' -f1)" != "$sum" ]; then
            echo "gate: input $path changed: the decoder fixtures need a new render" >&2
            exit 2
        fi
    done < "$REF_FIX/INPUTS"
    if [ -n "${REF_KEEP:-}" ] && [[ ${GATE_OUT:-} != /?* || $GATE_OUT == *..* ]]; then
        echo "gate: leg ref with REF_KEEP needs GATE_OUT, the absolute out dir REF_KEEP sits under" >&2
        exit 2
    fi
    if [ -n "${REF_KEEP:-}" ] && [[ $REF_KEEP != "${GATE_OUT%/}"/?* || $REF_KEEP == *..* ]]; then
        echo "gate: REF_KEEP $REF_KEEP is not a dir under GATE_OUT $GATE_OUT" >&2
        exit 2
    fi
    if [ -n "${REF_DUMPS:-}" ] && { [ ! -d "$REF_DUMPS/v1" ] || [ ! -d "$REF_DUMPS/android" ] ||
        [ ! -d "$REF_DUMPS/saf" ]; }; then
        echo "gate: REF_DUMPS $REF_DUMPS holds no v1, android and saf dumps, the form REF_KEEP leaves" >&2
        exit 2
    fi
}

gradle_usage() {
    local v
    for v in GATE_HOME GRADLE_USER_HOME; do
        if [[ ${!v:-} != /?* ]]; then
            echo "gate: leg $1 needs $v as an absolute path (GATE_HOME the home of Gradle, AGP and Robolectric, GRADLE_USER_HOME the Gradle user home)" >&2
            exit 2
        fi
    done
}

for leg in "$@"; do
    case $leg in
        gradle) gradle_usage gradle ;;
        shots)
            gradle_usage shots
            if [ -z "${FUNEOS_REF:-}" ]; then
                echo "gate: leg shots needs FUNEOS_REF, the funeOS shots as <dir>/<board>/<kind>.png" >&2
                exit 2
            fi ;;
        engine)
            if [ -z "${ANDROID_HOME:-}" ]; then
                echo "gate: leg engine needs ANDROID_HOME, the Android SDK with the NDK" >&2
                exit 2
            fi ;;
        native) ;;
        ref) ref_usage ;;
        repro)
            gradle_usage repro
            if [ -z "${ANDROID_HOME:-}" ]; then
                echo "gate: leg repro needs ANDROID_HOME, the Android SDK with the NDK and CMake 4.1.2" >&2
                exit 2
            fi ;;
        *) echo "gate: unknown leg $leg" >&2; exit 2 ;;
    esac
done

if [[ ${GATE_TMP:-} != /?* ]]; then
    echo "gate: set GATE_TMP, the absolute dir each run makes its tmp dir under" >&2
    exit 2
fi

if [ -e .git ]; then
    echo "gate: $root is a git checkout, run the gate in a mirror" >&2
    exit 2
fi

mkdir -p "$GATE_TMP"
tmp=$(mktemp -d "$GATE_TMP/gate.XXXX")
trap 'rm -rf "${tmp:?}"' EXIT

mirror() {
    [ -e local.properties ] || echo "sdk.dir=${ANDROID_HOME:?gate: set ANDROID_HOME to the Android SDK}" > local.properties
    sed -i '/^cmake.dir=/d' local.properties
    sed -i 's/^org.gradle.jvmargs=-Xmx2g /org.gradle.jvmargs=-Xmx3g /' gradle.properties
    grep -qxF kotlin.compiler.execution.strategy=in-process gradle.properties \
        || echo kotlin.compiler.execution.strategy=in-process >> gradle.properties
}

gradlew() {
    mkdir -p "$GATE_HOME"
    env HOME="$GATE_HOME" JAVA_HOME=/usr/lib/jvm/java-17-openjdk \
        ANDROID_USER_HOME="$GATE_HOME/.android" JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=$tmp -Duser.home=$GATE_HOME" \
        ./gradlew --no-daemon --max-workers=2 -PnoLastFm -Pandroid.builder.sdkDownload=false "$@"
}

gradle_leg() {
    mirror
    gradlew --continue check :app:assembleFdroidDebug :app:minifyFdroidBenchmarkWithR8
    local map usage calls
    calls=$(grep -o 'get([a-z_]*, "[A-Za-z]*"' engine/android/jni_core.cpp | sed 's/.*"\(.*\)"/\1/' | paste -sd'|')
    if [ -z "$calls" ]; then
        echo "gate: no JniHost upcall found in engine/android/jni_core.cpp Upcalls::bind" >&2
        return 1
    fi
    map=$(find app/build -path '*fdroidBenchmark*' -name mapping.txt -print -quit)
    usage=$(find app/build -path '*fdroidBenchmark*' -name usage.txt -print -quit)
    if [ -z "$map" ] || [ -z "$usage" ]; then
        echo "gate: no R8 mapping.txt or usage.txt for fdroidBenchmark under app/build" >&2
        return 1
    fi
    if ! grep -qx 'net\.seilent\.funeplayer\.engine\.JniHost -> net\.seilent\.funeplayer\.engine\.JniHost:' "$map" ||
        ! grep -qx 'net\.seilent\.funeplayer\.engine\.JniCore -> net\.seilent\.funeplayer\.engine\.JniCore:' "$map" ||
        awk -v calls="$calls" '/^[^ ]/ { host = $0 ~ /^net\.seilent\.funeplayer\.engine\.(JniHost|JniNative\$Host) -> / }
            host && match($0, " (" calls ")\\(") {
                name = substr($0, RSTART + 1, RLENGTH - 2)
                if ($NF != name) bad = 1
            }
            END { exit bad ? 0 : 1 }' "$map" ||
        grep -q '^net\.seilent\.funeplayer\.engine\.\(JniHost\|JniNative\$Host\|JniCore\)' "$usage"; then
        echo "gate: R8 renamed or removed JniHost, JniCore or a JniHost upcall ($map, $usage)" >&2
        return 1
    fi
}

shots_leg() {
    mirror
    local rc=0 unit=0 ink=0
    python3 kit/tools/inkband_test.py || unit=$?
    gradlew :ui:testDebugUnitTest --tests '*Sheet*' --rerun :app:testFdroidDebugUnitTest --tests '*Sheet*' --rerun || rc=$?
    python3 kit/tools/inkband.py --ref "$FUNEOS_REF" --tokens kit/tokens/funeos/player/ui/tokens.txt --allow tools/inkband-allow.txt \
        --k3 kit/k3.txt --report ui/build/sheets/inkband.txt ui/build/sheets app/build/sheets || ink=$?
    rc=$((rc > unit ? rc : unit))
    return $((rc > ink ? rc : ink))
}

jobs=${GATE_JOBS:-2}

engine_leg() {
    local ndk api abi pin nm syms
    pin=$( (cd engine/funeos && find player -type f | LC_ALL=C sort | xargs sha256sum) | sha256sum | cut -d' ' -f1)
    if [ "$pin" != "$(cat engine/SET.sha256)" ]; then
        echo "gate: engine/funeos hashes to $pin, engine/SET.sha256 pins $(cat engine/SET.sha256)" >&2
        return 1
    fi
    (cd engine/third_party && find . -type f ! -name SHA256SUMS ! -name PINS | sed 's|^\./||' | LC_ALL=C sort) > "$tmp/third.files"
    awk '{ print $2 }' engine/third_party/SHA256SUMS | LC_ALL=C sort > "$tmp/third.sums"
    if ! cmp -s "$tmp/third.files" "$tmp/third.sums" || ! (cd engine/third_party && sha256sum -c --quiet SHA256SUMS); then
        echo "gate: engine/third_party differs from its SHA256SUMS" >&2
        return 1
    fi
    if ! tools/pins.sh engine/funeos/player/audio tools/third-party.sh | cmp -s - engine/third_party/PINS; then
        echo "gate: engine/third_party/PINS (<) is not what the vendored build.sh and tools/third-party.sh pin (>):" >&2
        tools/pins.sh engine/funeos/player/audio tools/third-party.sh | diff engine/third_party/PINS - >&2 || true
        echo "gate: rerun tools/third-party.sh and update engine/CMakeLists.txt" >&2
        return 1
    fi
    ndk=$ANDROID_HOME/ndk/$(sed -n 's/^ *ndkVersion = "\(.*\)"$/\1/p' engine/build.gradle.kts)
    [ -f "$ndk/build/cmake/android.toolchain.cmake" ] || { echo "gate: no NDK at $ndk" >&2; return 1; }
    api=$(sed -n 's/^ *minSdk = \([0-9]*\)$/\1/p' engine/build.gradle.kts)
    [ -n "$api" ] || { echo "gate: no minSdk in engine/build.gradle.kts" >&2; return 1; }
    nm=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm
    [ -x "$nm" ] || { echo "gate: no llvm-nm at $nm" >&2; return 1; }
    local rc=0
    for abi in arm64-v8a armeabi-v7a x86_64; do
        if ! cmake -G Ninja -S engine -B "$tmp/engine-$abi" \
            -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI="$abi" \
            -DANDROID_PLATFORM="android-$api" -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release ||
            ! cmake --build "$tmp/engine-$abi" --parallel "$jobs" -- -k 0; then
            echo "gate: engine $abi failed" >&2
            rc=1
        elif ! syms=$("$nm" -D --defined-only "$tmp/engine-$abi/libfuneplayer.so" | awk '{ print $NF }' | paste -sd' ') ||
            [ "$syms" != JNI_OnLoad ]; then
            echo "gate: engine $abi libfuneplayer.so exports [$syms], want JNI_OnLoad alone" >&2
            rc=1
        fi
    done
    return "$rc"
}

native_leg() {
    cmake -G Ninja -S engine -B "$tmp/native" -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++ \
        -DCMAKE_BUILD_TYPE=Debug -DFP_SANITIZE=ON
    cmake --build "$tmp/native" --parallel "$jobs"
    env UBSAN_OPTIONS="halt_on_error=1:print_stacktrace=1:suppressions=$root/engine/host/ubsan.supp" \
        ctest --test-dir "$tmp/native" --output-on-failure
}

ref_leg() {
    local work dumps tube want rc=0 cmp=0
    if ! (cd "$REF_FIX" && sha256sum -c --quiet SHA256SUMS); then
        echo "gate: $REF_FIX differs from its SHA256SUMS" >&2
        return 1
    fi
    work=${REF_KEEP:-$tmp/ref}
    dumps=${REF_DUMPS:-$work}
    mkdir -p "$work"
    tube=$(sha256sum engine/tube/tube_tables.h | cut -d' ' -f1)
    want=$(cut -d' ' -f1 engine/TUBE.sha256)
    if [ "$tube" != "$want" ]; then
        echo "gate: engine/tube/tube_tables.h hashes to $tube, engine/TUBE.sha256 pins $want" >&2
        rc=1
    fi
    env TMPDIR="$tmp" tools/tube.sh "$work/tube_tables.h"
    if ! cmp -s "$work/tube_tables.h" engine/tube/tube_tables.h; then
        echo "gate: tools/tube.sh on this host differs from engine/tube/tube_tables.h;" \
            "regenerate: tools/tube.sh engine/tube/tube_tables.h" >&2
        rc=1
    fi
    if [ -z "${REF_DUMPS:-}" ]; then
        mkdir -p "$work/build"
        cmake -G Ninja -S engine -B "$work/build" -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++ \
            -DCMAKE_BUILD_TYPE=Release
        cmake --build "$work/build" --parallel "$jobs" --target refdump_android refdump_v1
        rm -rf "${work:?}/v1" "${work:?}/android" "${work:?}/saf"
        mkdir "$work/v1" "$work/android" "$work/saf"
        "$work/build/refdump_v1" ${REF_ONLY:+--only "$REF_ONLY"} engine/host/ref/cases.txt "$REF_FIX/fix" "$work/v1"
        "$work/build/refdump_android" ${REF_ONLY:+--only "$REF_ONLY"} engine/host/ref/cases.txt "$REF_FIX/fix" \
            "$work/android"
        "$work/build/refdump_android" --saf ${REF_ONLY:+--only "$REF_ONLY"} engine/host/ref/cases.txt "$REF_FIX/fix" \
            "$work/saf"
    fi
    python3 tools/refcmp.py --self-check
    python3 tools/refcmp.py ${REF_ONLY:+--only "$REF_ONLY"} --cases engine/host/ref/cases.txt --fix "$REF_FIX/fix" \
        --v1 "$dumps/v1" --android "$dumps/android" --saf "$dumps/saf" --report engine/build-ref/report.txt || cmp=$?
    if [ -n "${REF_KEEP:-}" ] && [ -f engine/build-ref/report.txt ]; then
        cp engine/build-ref/report.txt "$work/report.txt"
    fi
    return $((cmp > rc ? cmp : rc))
}

repro_one() {
    local hits
    hits=$(find "$1" -path "$2" -type f 2>/dev/null)
    if [ -z "$hits" ] || [ "$(printf '%s\n' "$hits" | wc -l)" -ne 1 ]; then
        echo "gate: repro: want one file for $2 under $1, found: ${hits:-none}" >&2
        return 1
    fi
    printf '%s\n' "$hits"
}

repro_section() {
    local nr name type addr off size rest at
    at=$2
    while read -r nr name type addr off size rest; do
        [ "$type" = NOBITS ] && continue
        if ((16#$off <= at && at < 16#$off + 16#$size)); then
            echo "$name"
            return
        fi
    done < <("$bin/llvm-readelf" -S -W "$1" | sed -n 's/^ *\[ *\([0-9]*\)\] /\1 /p' | awk '$1 > 0')
    echo "the ELF or program headers, or a gap between sections"
}

repro_diff() {
    local off
    off=$({ cmp "$1" "$2" 2>&1 || true; } | awk '{ for (i = 1; i < NF; i++) if ($i == "byte" || $i == "char") {
        n = $(i + 1); gsub(",", "", n); print (/EOF/ ? n : n - 1); exit } }')
    echo "gate: repro $abi: $3 files differ first at offset ${off:-?}, in $(repro_section "$1" "${off:-0}")" >&2
    diff <("$bin/llvm-readelf" -S -W "$1" | sed -n 's/^ *\[ *[0-9]*\] //p' | awk '{ print $1, $5 }') \
        <("$bin/llvm-readelf" -S -W "$2" | sed -n 's/^ *\[ *[0-9]*\] //p' | awk '{ print $1, $5 }') |
        sed -n "s/^[<>] /gate: repro $abi: $3 section size differs: /p" >&2
}

repro_abi() {
    local bad=0 c f s u cd paths n p syms al aligns sec
    local -a forms=("$tmp/ra" "$tmp/repro-b" "$ANDROID_HOME" "$tmp/sdk-b" "$PWD" "$GATE_TMP" "$GATE_HOME" "$GRADLE_USER_HOME")
    local -A root strip unstrip
    p=$ndk
    forms+=("$p")
    while [ -L "$p" ]; do
        f=$(readlink "$p")
        [[ $f == /* ]] || f=$(dirname "$p")/$f
        p=$f
        forms+=("$p")
    done
    forms+=("$(readlink -f "$ndk")")
    root[a]=$tmp/ra
    root[b]=$tmp/repro-b
    for c in a b; do
        f=${root[$c]}
        strip[$c]=$(repro_one "$f/app/build/intermediates/stripped_native_libs" "*/lib/$abi/libfuneplayer.so") ||
            return 1
        unstrip[$c]=$(repro_one "$f/engine/build/intermediates/cxx/RelWithDebInfo" "*/obj/$abi/libfuneplayer.so") ||
            return 1
    done
    for c in a b; do
        echo "repro $abi $c: stripped sha256 $(sha256sum "${strip[$c]}" | cut -d' ' -f1)"
        echo "repro $abi $c: build id $("$bin/llvm-readelf" -n "${strip[$c]}" | sed -n 's/.*Build ID: //p')"
        echo "repro $abi $c: LOAD align $("$bin/llvm-readelf" -l -W "${strip[$c]}" | awk '$1 == "LOAD" { print $NF }' |
            paste -sd' ')"
    done
    if ! cmp -s "${strip[a]}" "${strip[b]}"; then
        bad=1
        echo "gate: repro $abi: the stripped libfuneplayer.so of the two copies differ" >&2
        repro_diff "${strip[a]}" "${strip[b]}" stripped
        repro_diff "${unstrip[a]}" "${unstrip[b]}" unstripped
    fi
    for c in a b; do
        u=${unstrip[$c]}
        paths=$tmp/repro-paths-$c
        cd=$tmp/repro-cd-$c
        : > "$paths"
        : > "$cd"
        if ! "$bin/llvm-dwarfdump" --debug-info --debug-line "$u" | awk -v paths="$paths" -v cd="$cd" '
            /DW_AT_comp_dir/ && !seen { sub(/^ */, ""); print > cd; seen = 1 }
            { s = $0; while (match(s, /"[^"]*"/)) { v = substr(s, RSTART, RLENGTH); if (v ~ /^"\//) print v > paths
                s = substr(s, RSTART + RLENGTH) } }'; then
            bad=1
            echo "gate: repro $abi: llvm-dwarfdump of $u failed" >&2
        fi
        if [ -s "$cd" ]; then
            echo "repro $abi $c: $(cat "$cd")"
        else
            bad=1
            echo "gate: repro $abi: no DW_AT_comp_dir in the DWARF of $u" >&2
        fi
        sort -u -o "$paths" "$paths"
        n=$(wc -l < "$paths")
        if [ "$n" -gt 0 ]; then
            bad=1
            echo "gate: repro $abi: $n absolute paths in the DWARF of $u, the first five:" >&2
            sed -n 1,5p "$paths" >&2
        fi
        s=${strip[$c]}
        if ! sec=$("$bin/llvm-readelf" -S -W "$s"); then
            bad=1
            echo "gate: repro $abi: llvm-readelf -S of $s failed" >&2
        elif grep -q ' \.debug_' <<< "$sec"; then
            bad=1
            echo "gate: repro $abi: the stripped $s holds .debug_ sections, so AGP packaged it unstripped" >&2
        fi
        if ! "$bin/llvm-strings" -a "$s" > "$tmp/repro-strings" || [ ! -s "$tmp/repro-strings" ]; then
            bad=1
            echo "gate: repro $abi: llvm-strings of $s failed or printed nothing" >&2
        fi
        for p in "${forms[@]}"; do
            if grep -qF "$p" "$tmp/repro-strings"; then
                bad=1
                echo "gate: repro $abi: the stripped $s holds the path $p" >&2
            fi
        done
        if grep -qE '^/.*\.(c|cc|cpp|h|hpp|inc)$' "$tmp/repro-strings"; then
            bad=1
            echo "gate: repro $abi: the stripped $s holds absolute source paths, the first five:" >&2
            grep -E '^/.*\.(c|cc|cpp|h|hpp|inc)$' "$tmp/repro-strings" | sed -n 1,5p >&2
        fi
        syms=$("$bin/llvm-nm" -D --defined-only "$s" | awk '{ print $NF }' | paste -sd' ')
        if [ "$syms" != JNI_OnLoad ]; then
            bad=1
            echo "gate: repro $abi: $s exports [$syms], want JNI_OnLoad alone" >&2
        fi
        aligns=$("$bin/llvm-readelf" -l -W "$s" | awk '$1 == "LOAD" { print $NF }')
        if [ -z "$aligns" ]; then
            bad=1
            echo "gate: repro $abi: llvm-readelf -l of $s shows no LOAD" >&2
        elif [ "$abi" = arm64-v8a ]; then
            for al in $aligns; do
                if ((al < 0x4000)); then
                    bad=1
                    echo "gate: repro $abi: a LOAD of $s aligns at $al, want at least 0x4000" >&2
                    "$bin/llvm-readelf" -l -W "$s" | awk '$1 == "LOAD"' >&2
                fi
            done
        fi
        f=$(find "${root[$c]}/engine/.cxx" -path "*/$abi/metadata_generation_command.txt" 2>/dev/null | sed -n 1p)
        if [ -n "$f" ]; then
            echo "repro $abi $c: AGP CMake args $(tr '\n' ' ' < "$f")"
        else
            echo "repro $abi $c: no metadata_generation_command.txt found"
        fi
    done
    return "$bad"
}

repro_record() {
    local c f cache v tool
    for c in ra repro-b; do
        cache=$(find "$tmp/$c/engine/.cxx" -name CMakeCache.txt 2>/dev/null | LC_ALL=C sort | sed -n 1p)
        if [ -z "$cache" ]; then
            echo "repro $c: no CMakeCache.txt under engine/.cxx"
            continue
        fi
        v=$(sed -n 's/^CMAKE_ANDROID_NDK:[A-Z]*=//p' "$cache")
        if [ -z "$v" ]; then
            f=$(find "$tmp/$c/engine/.cxx" -name metadata_generation_command.txt 2>/dev/null | sed -n 1p)
            v=$([ -n "$f" ] && grep -o 'CMAKE_ANDROID_NDK=[^ ]*' "$f" | sed -n 's/^CMAKE_ANDROID_NDK=//p;q')
        fi
        echo "repro $c: CMAKE_ANDROID_NDK ${v:-not recorded}"
        for tool in CMAKE_COMMAND CMAKE_MAKE_PROGRAM; do
            v=$(sed -n "s/^$tool:[A-Z]*=//p" "$cache")
            if [ -n "$v" ] && [ -x "$v" ]; then
                echo "repro $c: $tool $v, $("$v" --version | sed -n 1p)"
            else
                echo "repro $c: $tool ${v:-not in the cache}"
            fi
        done
    done
    echo "repro: committed tube table sha256 $(sha256sum engine/tube/tube_tables.h | cut -d' ' -f1)"
    echo "repro: host $(c++ --version | sed -n 1p)"
    echo "repro: $(/usr/lib/jvm/java-17-openjdk/bin/java -version 2>&1 | sed -n 1p)"
    echo "repro: copies $(du -sh "$tmp/ra" "$tmp/repro-b" | awk '{ print $1 }' | paste -sd' ')"
}

repro_leg() {
    local ndk bin abis abi tool e c t0 t1 rc=0
    t0=$(date +%s)
    ndk=$ANDROID_HOME/ndk/$(sed -n 's/^ *ndkVersion = "\(.*\)"$/\1/p' engine/build.gradle.kts)
    bin=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
    for tool in llvm-readelf llvm-dwarfdump llvm-strings llvm-nm; do
        [ -x "$bin/$tool" ] || { echo "gate: no $tool at $bin" >&2; return 1; }
    done
    abis=$(sed -n '/getByName("release")/,/}/s/.*abiFilters += listOf(\(.*\)).*/\1/p' engine/build.gradle.kts |
        tr -d '",')
    [ -n "$abis" ] || { echo "gate: no release abiFilters in engine/build.gradle.kts" >&2; return 1; }
    mirror
    for c in "$tmp/ra" "$tmp/repro-b"; do
        rsync -a --exclude build/ --exclude .gradle/ --exclude .kotlin/ --exclude .cxx/ ./ "$c/"
    done
    mkdir "$tmp/sdk-b"
    for e in "$ANDROID_HOME"/* "$ANDROID_HOME"/.[!.]*; do
        if [ -e "$e" ]; then
            ln -s "$e" "$tmp/sdk-b/"
        fi
    done
    sed -i "s|^sdk.dir=.*|sdk.dir=$tmp/sdk-b|" "$tmp/repro-b/local.properties"
    for c in ra repro-b; do
        (cd "$tmp/$c" && gradlew --console=plain --no-build-cache --no-configuration-cache \
            :app:stripFdroidReleaseDebugSymbols) > "$tmp/gradle-$c.log" 2>&1 || {
            rc=$?
            echo "gate: repro: the Gradle build in $tmp/$c failed, its log ends:" >&2
            tail -n 60 "$tmp/gradle-$c.log" >&2
            return "$rc"
        }
    done
    t1=$(date +%s)
    for abi in $abis; do
        repro_abi || rc=1
    done
    echo "repro: checks $(($(date +%s) - t1)) s"
    repro_record || true
    echo "repro: $(($(date +%s) - t0)) s"
    return "$rc"
}

worst=0
for leg in "$@"; do
    set +e
    (
        set -e
        "${leg}_leg"
    )
    rc=$?
    set -e
    echo "gate: leg $leg rc=$rc" >&2
    if [ "$rc" -gt "$worst" ]; then
        worst=$rc
    fi
done
exit "$worst"
