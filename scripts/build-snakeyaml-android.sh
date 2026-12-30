#!/usr/bin/env bash
# 重新生成 app/libs/snakeyaml-1.24-android.jar
# 背景：GeckoView 69 依赖的 snakeyaml 1.24 在 PropertyUtils 中引用了 Android 不存在的
# java.beans.Introspector / PropertyDescriptor，Android 4.2 的 Dalvik 校验类时直接抛
# VerifyError（GeckoRuntime.init -> DebugConfig.fromFile）。此脚本用补丁源码替换该类。
#
# 用法：scripts/build-snakeyaml-android.sh [原始 snakeyaml-1.24.jar 路径]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ORIG="${1:-$HOME/.gradle/caches/modules-2/files-2.1/org.yaml/snakeyaml/1.24/13a9c0d6776483c3876e3ff9384f9bb55b17001b/snakeyaml-1.24.jar}"
OUT="$ROOT/app/libs/snakeyaml-1.24-android.jar"
JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
JAR="${JAVA_HOME:+$JAVA_HOME/bin/}jar"

if [ ! -f "$ORIG" ]; then
  echo "找不到原始 jar: $ORIG" >&2
  exit 1
fi

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
"$JAVAC" --release 8 -cp "$ORIG" -d "$TMP" "$ROOT/scripts/patches/snakeyaml/PropertyUtils.java"
cp "$ORIG" "$OUT"
(cd "$TMP" && "$JAR" uf "$OUT" org/yaml/snakeyaml/introspector/PropertyUtils.class)
echo "已生成 $OUT"
# Gradle :app:prepareSnakeyamlAndroidJar 会在首次构建时自动调用本脚本生成补丁 jar。
