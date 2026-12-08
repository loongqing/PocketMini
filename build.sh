#!/usr/bin/env bash
# 在手机（或任何装了 JDK 的 Linux）上，用 aapt + javac + d8 + apksigner 直接出 APK。
# 不依赖 Gradle / Android Studio / Kotlin。
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
BT="${BUILD_TOOLS:-$SDK/build-tools/34.0.0}"
ANDROID_JAR="${ANDROID_JAR:-$SDK/platforms/android-30/android.jar}"
OUT=build
NAME=PocketMini

[ -f "$ANDROID_JAR" ] || { echo "找不到 android.jar: $ANDROID_JAR"; exit 1; }
command -v aapt >/dev/null || { echo "需要 aapt（apt-get install aapt）"; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/assets/builtin" "$OUT/apk"

echo "▸ 组装 assets（宿主资源 + examples 作为内置小程序）"
cp -r app/assets/. "$OUT/assets/"
for d in examples/*/; do
  [ -f "$d/mini.json" ] || continue
  n="$(basename "$d")"
  cp -r "$d" "$OUT/assets/builtin/$n"
  echo "  · builtin/$n"
done

echo "▸ aapt 打包资源"
aapt package -f \
  -M app/AndroidManifest.xml \
  -S app/res \
  -A "$OUT/assets" \
  -I "$ANDROID_JAR" \
  -F "$OUT/apk/base.apk"

echo "▸ javac 编译"
javac -nowarn --release 11 -classpath "$ANDROID_JAR" -d "$OUT/classes" \
  $(find app/java -name '*.java')

echo "▸ d8 转 dex"
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 26 \
  --lib "$ANDROID_JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

echo "▸ 合并 + 签名"
cp "$OUT/apk/base.apk" "$OUT/apk/app.apk"
(cd "$OUT/apk" && cp ../dex/classes.dex . && zip -q app.apk classes.dex)

KS="$OUT/pocketmini.jks"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass pocketmini -keypass pocketmini \
    -alias pocketmini -dname "CN=PocketMini,O=PocketMini,C=CN" -keyalg RSA -keysize 2048 \
    -validity 10000 >/dev/null 2>&1
fi

java -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool sign \
  --ks "$KS" --ks-pass pass:pocketmini --key-pass pass:pocketmini \
  --ks-key-alias pocketmini --out "$OUT/$NAME.apk" "$OUT/apk/app.apk"

echo
ls -lh "$OUT/$NAME.apk"
"$BT/aapt" dump badging "$OUT/$NAME.apk" 2>/dev/null | head -3 || true
echo "完成：$OUT/$NAME.apk"
