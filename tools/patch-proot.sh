#!/bin/bash
# v1.3.4 (BUILD-07): how app/src/main/jniLibs was produced (proot + talloc + android-shmem from the Termux repository).
# Re-run on a Linux machine with dpkg-deb and patchelf (pip install patchelf), then compare with tools/native-libs.sha256.
#   proot_5.1.107.104, libtalloc_2.5.0, libandroid-shmem_0.7 from
#   https://packages.termux.dev/apt/termux-main/dists/stable/main/binary-{aarch64,arm,x86_64}/Packages
set -euo pipefail
OUT=${1:-app/src/main/jniLibs}
declare -A ABI=( [aarch64]=arm64-v8a [arm]=armeabi-v7a [x86_64]=x86_64 )
for arch in aarch64 arm x86_64; do
  abi=${ABI[$arch]}; w=$(mktemp -d)
  for deb in proot libtalloc libandroid-shmem; do
    f=$(ls debs/${deb}_*_${arch}.deb)            # download the .debs listed above into ./debs first
    dpkg-deb -x "$f" "$w"
  done
  p=$w/data/data/com.termux/files/usr
  mkdir -p "$OUT/$abi"
  cp "$p/bin/proot" "$OUT/$abi/libproot.so"
  cp "$p/libexec/proot/loader" "$OUT/$abi/libproot-loader.so"
  [ -f "$p/libexec/proot/loader32" ] && cp "$p/libexec/proot/loader32" "$OUT/$abi/libproot-loader32.so"
  cp "$p/lib/libtalloc.so.2.5.0" "$OUT/$abi/libtalloc.so"
  cp "$p/lib/libandroid-shmem.so" "$OUT/$abi/"
  patchelf --replace-needed libtalloc.so.2 libtalloc.so --remove-rpath "$OUT/$abi/libproot.so"
  patchelf --set-soname libtalloc.so "$OUT/$abi/libtalloc.so"
  rm -rf "$w"
done
(cd "$OUT" && sha256sum */*.so) | diff - tools/native-libs.sha256 && echo "native libs match tools/native-libs.sha256"
