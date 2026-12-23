#!/bin/sh
# Package the APK with the tools of the SDK: aapt2, javac, d8, zipalign, apksigner. Run tools/build_android_win.sh first.
#   tools/build_apk_win.sh [output.apk]
# env (tools/local.env): ANDROID_SDK, JAVA_HOME, APK_WORK (scratch folder), KEYSTORE, KEYSTORE_PASSWORD, KEY_ALIAS
# VERSION_CODE, if set, wins over the versionCode of android/version.properties: a test APK with the code of the last
# release lets a device go back to that release.
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd -W 2>/dev/null || pwd); cd "$ROOT"
[ -f tools/local.env ] && . tools/local.env
BT=$ANDROID_SDK/build-tools/${BUILD_TOOLS:-36.1.0}; AJ=$ANDROID_SDK/platforms/${PLATFORM:-android-36}/android.jar
W=${APK_WORK:-$ROOT/build/apk}; S=android/app/src/main; PKG=org.ffpr.android
VC=${VERSION_CODE:-$(sed -n 's/^versionCode=//p' android/version.properties)}; VN=$(sed -n 's/^versionName=//p' android/version.properties)
OUT=${1:-$ROOT/out/FFPR-Recomp-$VN.apk}
rm -rf "$W"; mkdir -p "$W/gen/org/ffpr/android" "$W/classes" "$W/apk/lib" "$(dirname "$OUT")"
cat > "$W/gen/org/ffpr/android/BuildConfig.java" <<EOF
package $PKG;
final class BuildConfig { static final String VERSION_NAME = "$VN"; static final int VERSION_CODE = $VC; }
EOF
sed "s/<manifest /<manifest package=\"$PKG\" /; s/\${applicationId}/$PKG/g" $S/AndroidManifest.xml > "$W/AndroidManifest.xml"
"$BT/aapt2.exe" compile --dir $S/res -o "$W/res.zip"
"$BT/aapt2.exe" link -I "$AJ" --manifest "$W/AndroidManifest.xml" --min-sdk-version 29 --target-sdk-version 35 --version-code $VC --version-name "$VN" \
  ${DEBUGGABLE:+--debug-mode} --java "$W/gen" -o "$W/base.apk" "$W/res.zip"
find $S/java "$W/gen" -name '*.java' | sed 's/.*/"&"/' > "$W/sources.txt"
"$JAVA_HOME/bin/javac.exe" -nowarn --release 17 -encoding UTF-8 -classpath "$AJ" -d "$W/classes" "@$W/sources.txt" 2>&1 | grep -v '^Note:\|warning' || true
(cd "$W/classes" && "$JAVA_HOME/bin/jar.exe" cf ../classes.jar .)
"$JAVA_HOME/bin/java.exe" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 29 --lib "$AJ" --output "$W/apk" "$W/classes.jar"
cp -r $S/jniLibs/* "$W/apk/lib/"
cp -r $S/assets "$W/apk/assets"
cp "$W/base.apk" "$W/unaligned.apk"
(cd "$W/apk" && "$JAVA_HOME/bin/jar.exe" uf ../unaligned.apk classes.dex lib assets)
"$BT/zipalign.exe" -f -p 4 "$W/unaligned.apk" "$W/aligned.apk"
"$JAVA_HOME/bin/java.exe" -jar "$BT/lib/apksigner.jar" sign --ks "$KEYSTORE" --ks-pass "pass:${KEYSTORE_PASSWORD:-android}" --ks-key-alias "${KEY_ALIAS:-androiddebugkey}" \
  --key-pass "pass:${KEYSTORE_PASSWORD:-android}" --out "$OUT" "$W/aligned.apk"
rm -f "$OUT.idsig"; ls -l "$OUT"
