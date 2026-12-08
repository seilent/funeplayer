#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"

if [ $# -ne 0 ]; then
    echo "usage: tools/repro.sh" >&2
    exit 2
fi

for v in REPRO_TMP REPRO_HOME GRADLE_USER_HOME ANDROID_HOME; do
    if [[ ${!v:-} != /?* ]]; then
        echo "repro: set $v as an absolute path (REPRO_TMP the dir each run makes its tmp dir under, REPRO_HOME the home of Gradle and AGP, GRADLE_USER_HOME the Gradle user home, ANDROID_HOME the Android SDK with the NDK and CMake 4.1.2)" >&2
        exit 2
    fi
done

if [ -e .git ]; then
    echo "repro: $root is a git checkout, run it in a mirror" >&2
    exit 2
fi

mkdir -p "$REPRO_TMP"
tmp=$(mktemp -d "$REPRO_TMP/repro.XXXX")
trap 'rm -rf "${tmp:?}"' EXIT

mirror() {
    [ -e local.properties ] || echo "sdk.dir=$ANDROID_HOME" > local.properties
    sed -i '/^cmake.dir=/d' local.properties
    sed -i 's/^org.gradle.jvmargs=-Xmx2g /org.gradle.jvmargs=-Xmx3g /' gradle.properties
    grep -qxF kotlin.compiler.execution.strategy=in-process gradle.properties \
        || echo kotlin.compiler.execution.strategy=in-process >> gradle.properties
}

gradlew() {
    mkdir -p "$REPRO_HOME"
    env HOME="$REPRO_HOME" JAVA_HOME=/usr/lib/jvm/java-17-openjdk \
        ANDROID_USER_HOME="$REPRO_HOME/.android" JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=$tmp -Duser.home=$REPRO_HOME" \
        ./gradlew --no-daemon --offline --max-workers=2 -PnoLastFm -Pandroid.builder.sdkDownload=false "$@"
}

repro_one() {
    local hits
    hits=$(find "$1" -path "$2" -type f 2>/dev/null)
    if [ -z "$hits" ] || [ "$(printf '%s\n' "$hits" | wc -l)" -ne 1 ]; then
        echo "repro: want one file for $2 under $1, found: ${hits:-none}" >&2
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
    echo "repro: $abi: $3 files differ first at offset ${off:-?}, in $(repro_section "$1" "${off:-0}")" >&2
    diff <("$bin/llvm-readelf" -S -W "$1" | sed -n 's/^ *\[ *[0-9]*\] //p' | awk '{ print $1, $5 }') \
        <("$bin/llvm-readelf" -S -W "$2" | sed -n 's/^ *\[ *[0-9]*\] //p' | awk '{ print $1, $5 }') |
        sed -n "s/^[<>] /repro: $abi: $3 section size differs: /p" >&2
}

repro_abi() {
    local bad=0 c f u cd paths n
    local -A root strip unstrip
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
        echo "repro: $abi: the stripped libfuneplayer.so of the two copies differ" >&2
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
            echo "repro: $abi: llvm-dwarfdump of $u failed" >&2
        fi
        if [ -s "$cd" ]; then
            echo "repro $abi $c: $(cat "$cd")"
        else
            bad=1
            echo "repro: $abi: no DW_AT_comp_dir in the DWARF of $u" >&2
        fi
        sort -u -o "$paths" "$paths"
        n=$(wc -l < "$paths")
        if [ "$n" -gt 0 ]; then
            bad=1
            echo "repro: $abi: $n absolute paths in the DWARF of $u, the first five:" >&2
            sed -n 1,5p "$paths" >&2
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

rc=0
t0=$(date +%s)
ndk=$ANDROID_HOME/ndk/$(sed -n 's/^ *ndkVersion = "\(.*\)"$/\1/p' engine/build.gradle.kts)
bin=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
for tool in llvm-readelf llvm-dwarfdump; do
    [ -x "$bin/$tool" ] || { echo "repro: no $tool at $bin" >&2; exit 1; }
done
abis=$(sed -n '/getByName("release")/,/}/s/.*abiFilters += listOf(\(.*\)).*/\1/p' engine/build.gradle.kts |
    tr -d '",')
[ -n "$abis" ] || { echo "repro: no release abiFilters in engine/build.gradle.kts" >&2; exit 1; }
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
        :app:stripFdroidReleaseDebugSymbols :app:checkNativeLibFdroidRelease) > "$tmp/gradle-$c.log" 2>&1 || {
        rc=$?
        echo "repro: the Gradle build in $tmp/$c failed, its log ends:" >&2
        tail -n 60 "$tmp/gradle-$c.log" >&2
        exit "$rc"
    }
done
t1=$(date +%s)
for abi in $abis; do
    repro_abi || rc=1
done
echo "repro: checks $(($(date +%s) - t1)) s"
repro_record || true
echo "repro: $(($(date +%s) - t0)) s"
exit "$rc"
