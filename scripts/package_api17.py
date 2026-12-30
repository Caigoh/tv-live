#!/usr/bin/env python3
"""将 assembleDebug 产出的 APK 处理为兼容 Android 4.2 (API 17) 的安装包。

关键处理（全部保留 GeckoView 的 lib/*.so，绝不删除）：
1. 清理二进制 AndroidManifest.xml 中 AGP 注入的新属性：
   compileSdkVersion*、platformBuildVersion*、appComponentFactory、extractNativeLibs 等。
2. 重新打包：lib/*.so 使用 DEFLATE 压缩（4.2 安装时会解压，减小安装包拷贝体积）；
   resources.arsc 保持 STORED 不压缩。
3. zipalign -p 4 对齐。
4. apksigner 仅启用 v1 签名（禁用 v2/v3/v4 签名块，避免旧 zip 解析器报错；
   不使用 JDK jarsigner，避免 SHA 签名属性在 API<19 上验签失败）。

用法示例（密码通过环境变量传入，切勿写进仓库）：
  KS_PASS=xxxx KEY_PASS=xxxx python3 scripts/package_api17.py \
      app/build/outputs/apk/debug/app-debug.apk out.apk \
      --ks /path/to/release.keystore --ks-alias myalias
"""
import argparse
import os
import struct
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

RES_XML_TYPE = 0x0003
RES_STRING_POOL_TYPE = 0x0001
START_ELEMENT_TYPES = {0x0102, 0x0182}

ROOT_STRIP_ATTRS = {
    "compileSdkVersion", "compileSdkVersionCodename",
    "platformBuildVersionCode", "platformBuildVersionName",
}
APP_STRIP_ATTRS = {
    "appComponentFactory", "enableOnBackInvokedCallback", "extractNativeLibs",
}


def _read_string_pool(chunk: bytes, offset: int) -> list[str]:
    _, header_size, _ = struct.unpack_from("<HHI", chunk, offset)
    string_count, _style_count, flags, strings_start, _ = struct.unpack_from("<5I", chunk, offset + 8)
    is_utf8 = bool(flags & 0x00000100)
    offsets_base = offset + header_size
    strings_base = offset + strings_start
    out = []

    def u8len(pos: int):
        b = chunk[pos]
        if b & 0x80:
            return ((b & 0x7F) << 8) | chunk[pos + 1], pos + 2
        return b, pos + 1

    for i in range(string_count):
        rel = struct.unpack_from("<I", chunk, offsets_base + i * 4)[0]
        p = strings_base + rel
        if is_utf8:
            _, p = u8len(p)
            byte_len, p = u8len(p)
            out.append(chunk[p:p + byte_len].decode("utf-8", errors="replace"))
        else:
            first = struct.unpack_from("<H", chunk, p)[0]
            if first & 0x8000:
                length = ((first & 0x7FFF) << 16) | struct.unpack_from("<H", chunk, p + 2)[0]
                p += 4
            else:
                length = first
                p += 2
            out.append(chunk[p:p + length * 2].decode("utf-16-le", errors="replace"))
    return out


def strip_manifest_attrs(axml_bytes: bytes):
    axml = bytearray(axml_bytes)
    total_size = struct.unpack_from("<I", axml, 4)[0]
    if len(axml) != total_size or struct.unpack_from("<H", axml, 0)[0] != RES_XML_TYPE:
        raise ValueError("无效的 AndroidManifest.xml 二进制头")

    pos = 8
    strings = None
    removed = []
    while pos < len(axml):
        chunk_type, header_size, chunk_size = struct.unpack_from("<HHI", axml, pos)
        if chunk_size <= 0 or chunk_size < header_size:
            raise ValueError("损坏的 chunk 长度")
        if chunk_type == RES_STRING_POOL_TYPE and strings is None:
            strings = _read_string_pool(bytes(axml), pos)
        if chunk_type in START_ELEMENT_TYPES and strings is not None:
            ext_off = pos + header_size
            _, name_idx = struct.unpack_from("<II", axml, ext_off)
            elem_name = strings[name_idx] if name_idx != 0xFFFFFFFF else ""
            attr_start, attr_size, attr_count, id_idx = struct.unpack_from("<4H", axml, ext_off + 8)
            strip_set = ROOT_STRIP_ATTRS if elem_name == "manifest" else (APP_STRIP_ATTRS if elem_name == "application" else set())
            if strip_set:
                attrs_off = ext_off + attr_start
                ranges = []
                kept = 0
                new_id = 0
                for i in range(attr_count):
                    a_off = attrs_off + i * attr_size
                    _, aname_idx, _ = struct.unpack_from("<III", axml, a_off)
                    aname = strings[aname_idx]
                    if aname in strip_set:
                        ranges.append((a_off, a_off + attr_size))
                        removed.append(f"{elem_name}@{aname}")
                    else:
                        kept += 1
                        if id_idx > 0 and i == id_idx - 1:
                            new_id = kept
                if ranges:
                    for s, e in reversed(ranges):
                        del axml[s:e]
                    removed_bytes = sum(e - s for s, e in ranges)
                    struct.pack_into("<H", axml, pos + 28, attr_count - len(ranges))
                    if id_idx > 0:
                        struct.pack_into("<H", axml, pos + 30, new_id)
                    struct.pack_into("<I", axml, pos + 4, chunk_size - removed_bytes)
                    pos += chunk_size - removed_bytes
                    continue
        pos += chunk_size
    struct.pack_into("<I", axml, 4, len(axml))
    return bytes(axml), removed


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("input", help="原始 APK 路径")
    ap.add_argument("output", help="输出 APK 路径")
    ap.add_argument("--ks", default=os.environ.get("KEYSTORE_FILE", ""), help="keystore 路径")
    ap.add_argument("--ks-alias", default=os.environ.get("KEY_ALIAS", ""), help="key alias")
    ap.add_argument("--android-sdk", default=os.environ.get("ANDROID_HOME", ""))
    args = ap.parse_args()

    ks_pass = os.environ.get("KS_PASS", "")
    key_pass = os.environ.get("KEY_PASS", ks_pass)
    if not args.ks or not args.ks_alias or not ks_pass:
        sys.exit("请提供 --ks / --ks-alias 及环境变量 KS_PASS（可选 KEY_PASS）")

    if not args.android_sdk:
        sys.exit("请设置 ANDROID_HOME 环境变量指向 Android SDK")
    bt_dir = Path(args.android_sdk) / "build-tools"
    ver_dir = sorted(bt_dir.iterdir(), key=lambda p: p.name, reverse=True)[0]
    zipalign = str(ver_dir / "zipalign")
    apksigner = str(ver_dir / "apksigner")

    in_path = Path(args.input)
    out_path = Path(args.output).resolve()
    out_path.parent.mkdir(parents=True, exist_ok=True)

    with tempfile.TemporaryDirectory() as tmp:
        raw_apk = Path(tmp) / "cleaned_unsigned.apk"
        aligned_apk = Path(tmp) / "aligned.apk"
        with zipfile.ZipFile(in_path, "r") as zin, zipfile.ZipFile(raw_apk, "w") as zout:
            for item in zin.infolist():
                name = item.filename
                if name.startswith("META-INF/") and (name.upper().endswith((".SF", ".RSA", ".DSA", ".EC", ".MF")) or name.startswith("META-INF/com/android/")):
                    continue
                data = zin.read(name)
                if name == "AndroidManifest.xml":
                    data, removed = strip_manifest_attrs(data)
                    print(f"[manifest] stripped attrs: {removed}")
                compress_type = zipfile.ZIP_STORED if name == "resources.arsc" else zipfile.ZIP_DEFLATED
                zout.writestr(zipfile.ZipInfo(name, date_time=item.date_time), data, compress_type=compress_type)
                zout.infolist()[-1].external_attr = item.external_attr

        subprocess.run([zipalign, "-f", "-p", "4", str(raw_apk), str(aligned_apk)], check=True)
        subprocess.run([
            apksigner, "sign",
            "--ks", args.ks,
            "--ks-key-alias", args.ks_alias,
            "--ks-pass", f"pass:{ks_pass}",
            "--key-pass", f"pass:{key_pass}",
            "--min-sdk-version", "17",
            "--v1-signing-enabled", "true",
            "--v2-signing-enabled", "false",
            "--v3-signing-enabled", "false",
            "--v4-signing-enabled", "false",
            "--out", str(out_path),
            str(aligned_apk),
        ], check=True)
        subprocess.run([apksigner, "verify", "--min-sdk-version", "17", "--verbose", str(out_path)], check=True)

    print(f"完成: {out_path} ({out_path.stat().st_size / 1024 / 1024:.2f} MB)")


if __name__ == "__main__":
    main()
