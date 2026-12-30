#!/usr/bin/env bash
# 交叉编译原版 EPG Rust 模组（libmytv_core.so）供 Android 老设备使用。
# 环境变量：
#   ANDROID_NDK_HOME  指向 NDK 根目录（需包含 llvm/bin 与 clang wrapper）
#   RUST_TARGET       默认 armv7-linux-androideabi（电视/老机顶盒 32 位 ARM）
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NDK_HOME="${ANDROID_NDK_HOME:-}"
if [ -z "$NDK_HOME" ] || [ ! -d "$NDK_HOME/toolchains/llvm/prebuilt" ]; then
  echo "请设置 ANDROID_NDK_HOME 指向 Android NDK 根目录" >&2
  exit 1
fi

PREBUILT_DIR="$(ls -d "$NDK_HOME"/toolchains/llvm/prebuilt/* | head -n 1)"
export PATH="$PREBUILT_DIR/bin:$PATH"

TARGET="${RUST_TARGET:-armv7-linux-androideabi}"
case "$TARGET" in
  armv7-linux-androideabi) ABI="armeabi-v7a" ;;
  aarch64-linux-android)   ABI="arm64-v8a" ;;
  *) echo "不支持的 RUST_TARGET: $TARGET" >&2; exit 1 ;;
esac

echo "[1/3] 确保 rustup 已安装 target: $TARGET"
rustup target add "$TARGET"

echo "[2/3] 编译原版 Rust EPG 模组 ($ABI, SysV hash)"
cd "$ROOT_DIR/core-rust"
cargo build -p mytv-jni --release --target "$TARGET"

OUT_DIR="$ROOT_DIR/android-jnilibs/$ABI"
mkdir -p "$OUT_DIR"
SO_SRC="target/$TARGET/release/libmytv_core.so"
SO_DST="$OUT_DIR/libmytv_core.so"
cp "$SO_SRC" "$SO_DST"
# 去掉 debug_info 等调试段压缩体积（保留动态符号表与 DT_HASH）
if command -v llvm-strip >/dev/null 2>&1; then
  llvm-strip --strip-debug "$SO_DST"
fi

echo "[3/3] 校验 ELF 哈希表与动态依赖符号"
llvm-readelf -d "$SO_DST" | grep -E "HASH|NEEDED" || true
DYN_OUT="$(llvm-readelf -d "$SO_DST")"
if echo "$DYN_OUT" | grep -q "(HASH)" && ! echo "$DYN_OUT" | grep -q "(GNU_HASH)"; then
  echo "PASS: 检测到纯 SysV HASH (DT_HASH)，无 GNU_HASH"
else
  echo "FAIL: DT_HASH 不合规，Android 4.2 linker 可能无法加载！" >&2
  exit 2
fi
echo "产物位置: $SO_DST"
