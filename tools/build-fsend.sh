#!/usr/bin/env bash
# Builds fsend for Android from the source in ./upstream and writes:
#   out/arm64-v8a/libfsend.so   for phones
#   out/x86_64/libfsend.so      for the emulated phone the workflow tests on
#   out/credits.txt             every license of everything inside the program
# Needs: Go (the version fsend's go.mod names), the Android NDK, FSEND_REF and FSEND_VERSION.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
cd "$here/upstream"

NDK="${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-}}"
test -d "$NDK" || { echo "Android NDK not found"; exit 1; }
bin="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"

# 1. The Android fix. Android does not let an app list the phone's network connections the standard way, so
#    fsend's same-network lookup finds nothing to work with. Both patches swap that one call for anet, a library
#    fsend already contains, which asks Android in the way it allows. On every other system anet does exactly
#    what the old call did.
git apply "$here/patches/fsend-android-interfaces.patch"
go mod vendor
patch -p1 --fuzz=0 --no-backup-if-mismatch -d vendor/github.com/pion/mdns/v2 < "$here/patches/pion-mdns-android-interfaces.patch"

# 2. Build. Same settings as fsend's own releases, plus:
#    -checklinkname=0     anet reaches into Go's network code in a way the Go linker refuses unless told otherwise
#    max-page-size=16384  newer Android phones only start programs laid out for 16 KB memory pages
v=github.com/polius/fsend/internal/version
flags="-s -w -checklinkname=0 -X $v.Version=$FSEND_VERSION -X $v.Commit=${FSEND_REF:0:7}+android -X $v.Date=$(git log -1 --format=%cs)"
flags="$flags -extldflags '-Wl,-z,max-page-size=16384'"
build() { # goarch, compiler, android folder name
  mkdir -p "$here/out/$3"
  CC="$bin/$2" GOOS=android GOARCH="$1" CGO_ENABLED=1 \
    go build -mod=vendor -trimpath -ldflags="$flags" -o "$here/out/$3/libfsend.so" ./cmd/fsend
}
build arm64 aarch64-linux-android31-clang arm64-v8a
build amd64 x86_64-linux-android31-clang x86_64

# 3. Credits: fsend first, then every module that ends up inside the phone's program, each with its license text.
credits="$here/out/credits.txt"
mods="$(CC="$bin/aarch64-linux-android31-clang" GOOS=android GOARCH=arm64 CGO_ENABLED=1 \
  go list -mod=vendor -deps -f '{{with .Module}}{{if .Version}}{{.Path}} {{.Version}}{{end}}{{end}}' ./cmd/fsend | sort -u)"
{
  echo "SSSHARE-WAVE: CREDITS AND LICENSES"
  echo
  echo "The file transfer in this app is fsend, written by Pol Alzina and released under the MIT License."
  echo "https://github.com/polius/fsend"
  echo "Ssshare-wave is not affiliated with fsend or its author, and not endorsed by them."
  echo
  echo "This app carries fsend $FSEND_VERSION (commit ${FSEND_REF:0:7}) with one small change so that it runs"
  echo "inside an Android app: where fsend, and the pion/mdns library it uses, list the phone's network"
  echo "connections, they now ask through the anet library. The exact change is in the patches folder of"
  echo "https://github.com/Hudsonvalley420/Ssshare-wave"
  echo
  echo "fsend is built with Go and stands on the open-source work listed here:"
  echo
  echo "$mods" | sed 's/^/  /'
  echo
  echo "================================================================================"
  echo "fsend"
  echo "================================================================================"
  cat LICENSE
  echo
  echo "================================================================================"
  echo "Go (the language and its standard library)"
  echo "================================================================================"
  cat "$(go env GOROOT)/LICENSE"
} > "$credits"
missing=0
while read -r path version; do
  [ -n "$path" ] || continue
  {
    echo
    echo "================================================================================"
    echo "$path $version"
    echo "================================================================================"
  } >> "$credits"
  found=0
  for f in "vendor/$path"/LICEN[SC]E* "vendor/$path"/COPYING* "vendor/$path"/NOTICE* "vendor/$path"/PATENTS*; do
    [ -f "$f" ] || continue
    found=1
    { echo "--- $(basename "$f")"; cat "$f"; echo; } >> "$credits"
  done
  if [ "$found" = 0 ]; then
    echo "(no license file was found in this module)" >> "$credits"
    echo "::warning::no license file found for $path"
    missing=$((missing + 1))
  fi
done <<< "$mods"
echo "Credits: $(echo "$mods" | wc -l) modules, $missing without a license file, $(wc -c < "$credits") bytes."
[ "$(echo "$mods" | wc -l)" -ge 10 ] || { echo "::error::the list of parts inside fsend came out too short"; exit 1; }

# 4. Report.
file "$here"/out/*/libfsend.so
for a in $("$bin/llvm-readelf" -lW "$here/out/arm64-v8a/libfsend.so" | awk '$1=="LOAD"{print $NF}'); do
  echo "arm64 LOAD segment aligned to $a"
  [ $((a)) -ge 16384 ] || { echo "::error::the phone program is not laid out for 16 KB pages"; exit 1; }
done
(cd "$here/out" && sha256sum */libfsend.so credits.txt)
