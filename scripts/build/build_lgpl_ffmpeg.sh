#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
# Reproducible dynamic LGPL-2.1+ FFmpeg build script for Chaos VR (ADR-005).
# Strictly disables GPL and nonfree components and builds replaceable shared .so libraries.
set -euo pipefail

FFMPEG_SRC="${1:-}"
OUT_PREFIX="${2:-/tmp/chaosvr-ffmpeg-arm64}"
ANDROID_NDK="${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/27.2.12479018}"

CONFIGURE_FLAGS=(
  --prefix="${OUT_PREFIX}"
  --enable-cross-compile
  --target-os=android
  --arch=aarch64
  --cpu=armv8-a
  --disable-gpl
  --disable-nonfree
  --enable-shared
  --disable-static
  --disable-programs
  --disable-doc
  --disable-symver
  --disable-everything
  --enable-avcodec
  --enable-avformat
  --enable-avutil
  --enable-swresample
  --enable-decoder=ac3,eac3,dca,opus,flac,ass,srt,subrip
  --enable-demuxer=matroska,flac,ogg,srt,ass
  --enable-parser=ac3,dca,opus,flac
  --enable-protocol=file
)

if [[ "${DRY_RUN:-0}" == "1" || -z "${FFMPEG_SRC}" ]]; then
  printf '%s\n' "LGPL-2.1+ FFmpeg configure flags:"
  printf '  %s\n' "${CONFIGURE_FLAGS[@]}"
  exit 0
fi

TOOLCHAIN="${ANDROID_NDK}/toolchains/llvm/prebuilt/linux-x86_64"
cd "${FFMPEG_SRC}"
./configure \
  "${CONFIGURE_FLAGS[@]}" \
  --cc="${TOOLCHAIN}/bin/aarch64-linux-android29-clang" \
  --cxx="${TOOLCHAIN}/bin/aarch64-linux-android29-clang++" \
  --strip="${TOOLCHAIN}/bin/llvm-strip"
make -j4
make install
