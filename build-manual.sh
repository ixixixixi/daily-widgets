#!/bin/bash
# 생활 위젯 수동 빌드 (Gradle 없이).
# Gradle 데몬은 localhost TCP를 쓰는데, 이 VM에서는 localhost TCP 연결이 안 돼
# Gradle 빌드가 불가능하다 (eptw-gas-app/build-apk.sh와 같은 사유).
# 그래서 aapt2 + javac + d8로 직접 빌드한다. 일반 PC에서는 ./gradlew :app:assembleDebug 가능.
#
# 준비물:
#   JAVA_HOME   JDK 17 (기본: ~/tools/jdk17)
#   ANDROID_SDK platforms/android-35 + build-tools/35.0.0 (기본: ./android-sdk)
#   manual-libs/ 아래 의존성 AAR/JAR (목록: manual-libs/deps.txt)
# 버전은 app/build.gradle의 versionCode/versionName에서 읽는다.
set -e
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_SDK:-$PWD/android-sdk}"
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
OUT="$PWD/manual-out"
PKG="com.dot.dailywidgets"

VERSION_CODE=$(grep -E "versionCode" app/build.gradle | grep -oE "[0-9]+")
VERSION_NAME=$(grep -E "versionName" app/build.gradle | sed -E "s/.*'([^']+)'.*/\1/")
APK="$PWD/releases/daily-widgets-v$VERSION_NAME.apk"

for need in "$JAVA_HOME/bin/java" "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$PLATFORM"; do
  if [ ! -e "$need" ]; then echo "준비물이 없습니다: $need" >&2; exit 1; fi
done

rm -rf "$OUT"
mkdir -p "$OUT/ext" "$OUT/res-zips" "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/lib/arm64-v8a"

echo "== 1. AAR 추출 =="
LIB_JARS=""
EXTRA_PKGS="$PKG"
ASSET_FLAGS=""
for aar in manual-libs/*.aar; do
  name=$(basename "$aar" .aar)
  dir="$OUT/ext/$name"
  mkdir -p "$dir"
  unzip -qo "$aar" -d "$dir"
  pkg=$(grep -o 'package="[^"]*"' "$dir/AndroidManifest.xml" | head -1 | cut -d'"' -f2)
  [ -n "$pkg" ] && EXTRA_PKGS="$EXTRA_PKGS:$pkg"
  [ -f "$dir/classes.jar" ] && LIB_JARS="$LIB_JARS:$dir/classes.jar"
  for j in "$dir"/libs/*.jar; do [ -f "$j" ] && LIB_JARS="$LIB_JARS:$j"; done
  if [ -d "$dir/assets" ] && [ -n "$(ls -A "$dir/assets" 2>/dev/null)" ]; then ASSET_FLAGS="$ASSET_FLAGS -A $dir/assets"; fi
  if [ -d "$dir/jni/arm64-v8a" ]; then cp "$dir"/jni/arm64-v8a/*.so "$OUT/lib/arm64-v8a/" 2>/dev/null || true; fi
  if [ -d "$dir/res" ] && [ -n "$(ls -A "$dir/res" 2>/dev/null)" ]; then
    "$BT/aapt2" compile --dir "$dir/res" -o "$OUT/res-zips/$name.zip"
  fi
done
for jar in manual-libs/*.jar; do LIB_JARS="$LIB_JARS:$jar"; done
echo "extra packages: $EXTRA_PKGS"

echo "== 2. aapt2 compile (앱 리소스) =="
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res-zips/app.zip"

echo "== 3. aapt2 link (버전 $VERSION_NAME / $VERSION_CODE) =="
python3 merge_manifest.py app/src/main/AndroidManifest.xml "$OUT/AndroidManifest.xml" "$PKG"
"$BT/aapt2" link -o "$OUT/app.unaligned.apk" \
  -I "$PLATFORM" \
  --manifest "$OUT/AndroidManifest.xml" \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME" \
  --java "$OUT/gen" \
  --extra-packages "$EXTRA_PKGS" \
  --auto-add-overlay \
  $ASSET_FLAGS \
  "$OUT"/res-zips/*.zip

echo "== 4. javac =="
find app/src/main/java -name '*.java' > "$OUT/sources.txt"
find "$OUT/gen" -name '*.java' >> "$OUT/sources.txt"
javac -encoding UTF-8 -source 17 -target 17 \
  -cp "$PLATFORM$LIB_JARS" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "== 5. d8 dex =="
(cd "$OUT/classes" && "$JAVA_HOME/bin/jar" cf "$OUT/app-classes.jar" .)
"$BT/d8" --lib "$PLATFORM" --min-api 28 --release \
  --output "$OUT/dex" \
  "$OUT/app-classes.jar" $(echo "$LIB_JARS" | tr ':' ' ')

echo "== 6. APK 조립 (dex + 네이티브 라이브러리) =="
cp "$OUT/app.unaligned.apk" "$OUT/app.apk"
(cd "$OUT/dex" && zip -q "$OUT/app.apk" classes*.dex)
(cd "$OUT" && zip -q app.apk lib/arm64-v8a/*.so)

echo "== 6.5 의존성 jar 루트 리소스 (v1.1.0 누락 사고 수정) =="
# Gradle은 의존성 jar 안의 비클래스 파일(*.properties, kotlin/*.kotlin_builtins,
# META-INF/services 등)도 APK 루트에 넣는다. v1.1.0 수동 빌드는 classes만 넣어
# 이 파일들이 통째로 빠졌고, 라이브러리 시작 코드가 읽는 리소스가 없어
# 앱 실행 시 크래시하는 원인 후보가 됐다. 여기서 jar들을 순회해 채운다.
python3 - "$OUT" <<'PYEOF'
import glob, os, sys, zipfile
out = sys.argv[1]
root = os.path.join(out, "rootres")
os.makedirs(root, exist_ok=True)
jars = sorted(glob.glob(os.path.join(out, "ext", "*", "classes.jar"))
              + glob.glob(os.path.join(out, "ext", "*", "libs", "*.jar"))
              + glob.glob("manual-libs/*.jar"))
seen = set()
for jar in jars:
    try: z = zipfile.ZipFile(jar)
    except Exception: continue
    for info in z.infolist():
        n = info.filename
        if info.is_dir() or n.endswith(".class"): continue
        if n == "AndroidManifest.xml": continue
        up = n.upper()
        if up in ("META-INF/MANIFEST.MF",) or up.endswith((".SF", ".RSA", ".DSA")): continue
        if n in seen: continue
        seen.add(n)
        dest = os.path.join(root, n)
        os.makedirs(os.path.dirname(dest), exist_ok=True)
        with open(dest, "wb") as f: f.write(z.read(info))
print(f"root resources: {len(seen)} files")
PYEOF
if [ -n "$(ls -A "$OUT/rootres" 2>/dev/null)" ]; then
  (cd "$OUT/rootres" && zip -q -r "$OUT/app.apk" .)
fi

echo "== 7. zipalign + 서명 =="
KEYSTORE="$PWD/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KEYSTORE" -storepass android \
    -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" -noprompt
fi
mkdir -p releases
"$BT/zipalign" -f 4 "$OUT/app.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android \
  --key-pass pass:android --out "$APK" "$OUT/app-aligned.apk"
"$BT/apksigner" verify "$APK"
ls -lh "$APK"
echo "BUILD OK: $APK"
