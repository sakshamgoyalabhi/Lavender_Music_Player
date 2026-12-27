#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
: "${JAVA_HOME:=/opt/android-studio/jbr}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
SDK="$ANDROID_HOME"
BT="$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
if [ -f "$SDK/platforms/android-36/android.jar" ]; then PLAT="$SDK/platforms/android-36/android.jar"; else PLAT="$(find "$SDK/platforms" -name android.jar | sort -V | tail -1)"; fi
[ -x "$BT/aapt2" ] && [ -f "$PLAT" ] || { echo 'Android SDK build tools and platform required'; exit 1; }
OUT="$PWD/build"; mkdir -p "$OUT"; rm -rf "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/resources.zip" "$OUT/unsigned.apk" "$OUT/aligned.apk" "$OUT/classes.jar"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" dist
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/resources.zip"
python3 - "$OUT" <<'MANIFEST'
import pathlib,sys
p=pathlib.Path(sys.argv[1])/'AndroidManifest.xml'
p.write_text(pathlib.Path('app/src/main/AndroidManifest.xml').read_text().replace('<manifest ', '<manifest package="com.saksham.haze" ', 1))
MANIFEST
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$PLAT" --manifest "$OUT/AndroidManifest.xml" --java "$OUT/gen" --min-sdk-version 26 --target-sdk-version 36 --version-code 1 --version-name 1.0 "$OUT/resources.zip"
find app/src/main/java "$OUT/gen" -name '*.java' -print > "$OUT/sources.txt"
javac --release 8 -encoding UTF-8 -cp "$PLAT" -d "$OUT/classes" @"$OUT/sources.txt"
jar cf "$OUT/classes.jar" -C "$OUT/classes" .
"$BT/d8" --lib "$PLAT" --min-api 26 --output "$OUT/dex" "$OUT/classes.jar"
python3 - "$OUT" <<'PY'
import pathlib,sys,zipfile
out=pathlib.Path(sys.argv[1])
with zipfile.ZipFile(out/'unsigned.apk','a',compression=zipfile.ZIP_DEFLATED) as z:
    for p in sorted((out/'dex').glob('classes*.dex')): z.write(p,p.name)
PY
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
KEY="$OUT/haze-debug.jks"
if [ ! -f "$KEY" ]; then
  keytool -genkeypair -keystore "$KEY" -storepass android -keypass android -alias haze-debug -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Haze Development, O=Haze, C=IN" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KEY" --ks-pass pass:android --key-pass pass:android --ks-key-alias haze-debug --out dist/Haze_Music_Player.apk "$OUT/aligned.apk"
"$BT/apksigner" verify --verbose --print-certs dist/Haze_Music_Player.apk
"$BT/zipalign" -c 4 dist/Haze_Music_Player.apk
"$BT/aapt2" dump badging dist/Haze_Music_Player.apk | head -n 16
