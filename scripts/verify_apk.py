#!/usr/bin/env python3
"""API 17 (Android 4.2) 安装包静态验收脚本。

检查项：
- minSdkVersion 必须为 17
- DEX 文件存在且 magic 为 dex 035（不允许多 dex 无 MultiDex 初始化）
- lib 目录只包含允许的 ABI（armeabi-v7a）
- 每一个 .so 都包含 SysV DT_HASH 且不依赖 GNU_HASH
- GeckoView 的 assets/omni.ja 存在
"""
import argparse
import os
import subprocess
import sys
import tempfile
import zipfile

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    ap.add_argument("--android-sdk", default=os.environ.get("ANDROID_HOME", ""))
    ap.add_argument("--ndk", default=os.environ.get("ANDROID_NDK_HOME", ""))
    args = ap.parse_args()

    if not args.ndk:
        sys.exit("请设置 ANDROID_NDK_HOME 环境变量")

    if not args.android_sdk:
        sys.exit("请设置 ANDROID_HOME 环境变量")
    bt_dir = os.path.join(args.android_sdk, "build-tools")
    bt = sorted(os.listdir(bt_dir))[-1]
    aapt = os.path.join(bt_dir, bt, "aapt")
    readelf = os.path.join(args.ndk, "toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf")

    badging = subprocess.run([aapt, "dump", "badging", args.apk], capture_output=True, text=True, check=True).stdout
    min_ok = "sdkVersion:'17'" in badging
    print(f"[{'OK' if min_ok else 'FAIL'}] minSdkVersion==17")

    failures = 0 if min_ok else 1
    with zipfile.ZipFile(args.apk) as z:
        names = z.namelist()
        dexes = [n for n in names if n.startswith("classes") and n.endswith(".dex")]
        dex_ok = len(dexes) == 1 and z.read(dexes[0])[:8] == b"dex\n035\x00"
        print(f"[{'OK' if dex_ok else 'FAIL'}] 单 DEX 且版本 035: {dexes}")
        failures += 0 if dex_ok else 1

        abis = sorted(set(n.split("/")[1] for n in names if n.startswith("lib/") and n.endswith(".so")))
        abi_ok = abis == ["armeabi-v7a"]
        print(f"[{'OK' if abi_ok else 'FAIL'}] ABI 列表: {abis}")
        failures += 0 if abi_ok else 1

        has_omni = "assets/omni.ja" in names
        print(f"[{'OK' if has_omni else 'FAIL'}] assets/omni.ja 存在")
        failures += 0 if has_omni else 1

        with tempfile.TemporaryDirectory() as tmp:
            for n in names:
                if n.startswith("lib/") and n.endswith(".so"):
                    p = os.path.join(tmp, os.path.basename(n))
                    with open(p, "wb") as f:
                        f.write(z.read(n))
                    dyn = subprocess.run([readelf, "-d", p], capture_output=True, text=True).stdout
                    so_ok = ("(HASH)" in dyn) and ("(GNU_HASH)" not in dyn)
                    print(f"[{'OK' if so_ok else 'FAIL'}] SysV HASH: {os.path.basename(n)}")
                    if not so_ok:
                        failures += 1

    if failures:
        sys.exit(f"验收失败，共 {failures} 项不合规")
    print("全部 API 17 静态检查通过。")

if __name__ == "__main__":
    main()
