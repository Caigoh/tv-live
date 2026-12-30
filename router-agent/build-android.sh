#!/bin/sh
# 为酷开 4.2.2 (API17, armv7) 构建电视本机代理。
# Rust 的 armv7 Android 标准库按 API21 链接，会引用旧 libc 没有的 signal / dl_iterate_phdr；
# 用 android17-shim.c 提供兼容符号，再链接进可执行文件。
set -e
cd "$(dirname "$0")"
NDK=${ANDROID_NDK_HOME:-/home/user/.tools/android-ndk-r27c}
CLANG="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi21-clang"
OUT=${TMPDIR:-/tmp}/mytv-android17-shim.o
"$CLANG" -c android17-shim.c -o "$OUT"
AR="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-ar"
RUSTFLAGS="-C link-arg=$OUT" \
CC_armv7_linux_androideabi="$CLANG" \
AR_armv7_linux_androideabi="$AR" \
CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$CLANG" \
cargo build --release --offline --target armv7-linux-androideabi
