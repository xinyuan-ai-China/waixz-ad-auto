#!/usr/bin/env bash
# Gradle-free Android build (Linux / macOS / Git Bash on Windows):
#   aapt2 -> javac -> d8 -> zip(classes.dex) -> zipalign -> apksigner
#
# Required env:
#   ANDROID_SDK_ROOT (or ANDROID_HOME) with build-tools + platforms/android-35
# Optional env:
#   VERSION_NAME, VERSION_CODE   override AndroidManifest.xml
#   KEYSTORE, KS_PASS, KEY_ALIAS signing key (defaults to ./debug.keystore, android, androiddebugkey)
#   ANDROID_BUILD_TOOLS          explicit build-tools directory
set -euo pipefail

cd "$(dirname "$0")"

EXE=""
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) EXE=".exe" ;;
esac

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
    echo "ERROR: set ANDROID_SDK_ROOT (or ANDROID_HOME) to your Android SDK" >&2
    exit 1
fi

if [ -n "${ANDROID_BUILD_TOOLS:-}" ]; then
    BT="$ANDROID_BUILD_TOOLS"
else
    BT="$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1 || true)"
    [ -n "$BT" ] || { echo "ERROR: no build-tools found under $SDK/build-tools" >&2; exit 1; }
fi
BT="${BT%/}"

PLATFORM_JAR="$SDK/platforms/android-35/android.jar"
[ -f "$PLATFORM_JAR" ] || PLATFORM_JAR="$SDK/pf/android-35/android.jar"
[ -f "$PLATFORM_JAR" ] || { echo "ERROR: android-35 platform not found" >&2; exit 1; }

AAPT2="$BT/aapt2$EXE"
ZIPALIGN="$BT/zipalign$EXE"
if [ -n "$EXE" ]; then
    D8="$BT/d8.bat"
    APKSIGNER="$BT/apksigner.bat"
else
    D8="$BT/d8"
    APKSIGNER="$BT/apksigner"
fi
for f in "$AAPT2" "$ZIPALIGN" "$APKSIGNER"; do
    [ -e "$f" ] || { echo "ERROR: missing $f" >&2; exit 1; }
done

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac$EXE" ]; then
    JAVAC="$JAVA_HOME/bin/javac$EXE"
else
    JAVAC="$(command -v javac || true)"
fi
[ -n "$JAVAC" ] || { echo "ERROR: javac not found (set JAVA_HOME, JDK 17 recommended)" >&2; exit 1; }
# d8 / apksigner are launchers that need java on PATH
if [ -n "${JAVA_HOME:-}" ]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi

VERSION_NAME="${VERSION_NAME:-$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -1)}"
VERSION_CODE="${VERSION_CODE:-$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' AndroidManifest.xml | head -1)}"
VERSION_NAME="${VERSION_NAME:-1.0}"
VERSION_CODE="${VERSION_CODE:-1}"

KEYSTORE="${KEYSTORE:-debug.keystore}"
KS_PASS="${KS_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
if [ ! -f "$KEYSTORE" ]; then
    echo "ERROR: keystore not found: $KEYSTORE" >&2
    exit 1
fi

OUT=out
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "==> aapt2 compile"
"$AAPT2" compile --dir res -o "$OUT/res.zip"

echo "==> aapt2 link (versionName=$VERSION_NAME versionCode=$VERSION_CODE)"
"$AAPT2" link \
    -I "$PLATFORM_JAR" \
    --manifest AndroidManifest.xml \
    --java "$OUT/gen" \
    --min-sdk-version 21 \
    --target-sdk-version 33 \
    --version-code "$VERSION_CODE" \
    --version-name "$VERSION_NAME" \
    -o "$OUT/app-unsigned.apk" "$OUT/res.zip"

echo "==> javac"
find src "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -nowarn \
    -bootclasspath "$PLATFORM_JAR" -classpath "$PLATFORM_JAR" \
    -d "$OUT/classes" @"$OUT/sources.txt"

echo "==> d8"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$D8" --lib "$PLATFORM_JAR" --min-api 21 --output "$OUT/dex" $(cat "$OUT/classes.txt")

echo "==> add classes.dex"
PY=""
for c in python3 python; do
    if command -v "$c" >/dev/null 2>&1 && "$c" -c "import zipfile" >/dev/null 2>&1; then
        PY="$c"
        break
    fi
done
[ -n "$PY" ] || { echo "ERROR: python3 not found (needed to inject classes.dex)" >&2; exit 1; }
"$PY" - "$OUT/app-unsigned.apk" "$OUT/dex/classes.dex" <<'PY'
import shutil, sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
shutil.copyfile(apk, apk + ".tmp")
with zipfile.ZipFile(apk + ".tmp", "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
shutil.move(apk + ".tmp", apk)
PY

echo "==> zipalign"
"$ZIPALIGN" -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"

echo "==> apksigner"
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" \
    --ks-key-alias "$KEY_ALIAS" --key-pass "pass:$KS_PASS" \
    --out waixz-farm.apk "$OUT/app-aligned.apk"
rm -f waixz-farm.apk.idsig

"$APKSIGNER" verify --print-certs waixz-farm.apk | head -3
echo
echo "OK: $(pwd)/waixz-farm.apk"
ls -l waixz-farm.apk
