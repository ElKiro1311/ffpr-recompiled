#!/bin/bash
# Runs the real SaveCopies and RecompSaveDoor on this PC (minimal Android substitutes in
# tools/test-copies/stubs, invented saves only) and checks the fixes of the pull request 10
# review. Writes only inside work/. Exits 0 only if every fix is in.
# The thread/button guards live in Android-only classes (GameActivity/Launcher), which cannot
# run here; they are checked in the source below, in the methods that must hold them.
set -u
cd "$(dirname "$0")/../.." || exit 1

SRC="port/android/app/src/main/java"
WORK="work/test-copies"
fail=0
note() { echo "[FALLO] $1"; fail=1; }

JAVA_HOME="${JAVA_HOME:-}"
JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
command -v "$JAVAC" >/dev/null 2>&1 || JAVAC="javac"
command -v "$JAVA" >/dev/null 2>&1 || JAVA="java"
command -v "$JAVAC" >/dev/null 2>&1 || { echo "no javac found: set JAVA_HOME or add javac to PATH" >&2; exit 1; }
command -v "$JAVA" >/dev/null 2>&1 || { echo "no java found: set JAVA_HOME or add java to PATH" >&2; exit 1; }

rm -rf "$WORK"
mkdir -p "$WORK/classes" "$WORK/data" || exit 1

echo "=== Compiling the real SaveCopies + RecompSaveDoor with substitutes ==="
# shellcheck disable=SC2046
"$JAVAC" --release 17 -encoding UTF-8 -Xlint:all -d "$WORK/classes" \
    $(find port/tools/test-copies/stubs -name '*.java' | sort) \
    "$SRC/org/ffpr/android/SaveCopies.java" \
    "$SRC/com/recomplauncher/savedoor/RecompSaveDoor.java" \
    port/tools/test-copies/TestCopies.java || exit 1

echo "=== Running TestCopies (small heap, on purpose) ==="
"$JAVA" -Xmx64m -cp "$WORK/classes" org.ffpr.android.TestCopies "$WORK/data" || fail=1

echo "=== Source guards that only Android can run ==="
onstop=$(awk '/protected void onStop/,/private void copySaves/' "$SRC/org/ffpr/android/GameActivity.java")
case "$onstop" in
    *PREF_COPIES*new\ Thread*) echo "[OK] ONSTOP_THREAD_GATED" ;;
    *) note "ONSTOP_THREAD_GATED :: onStop creates the copies thread without reading PREF_COPIES first" ;;
esac

goback=$(awk '/private void goBack\(String game/,/private void refreshWalk/' "$SRC/org/ffpr/android/Launcher.java")
case "$goback" in
    *backBtn.setEnabled\(false\)*) echo "[OK] BACK_BUTTON_DISABLED" ;;
    *) note "BACK_BUTTON_DISABLED :: goBack does not disable backBtn while it runs" ;;
esac
case "$goback" in
    *backBtn.setEnabled\(true\)*) echo "[OK] BACK_BUTTON_REENABLED" ;;
    *) note "BACK_BUTTON_REENABLED :: goBack does not re-enable backBtn when it ends" ;;
esac

if [ "$fail" -eq 0 ]; then echo "SUMMARY: test_copies OK"; else echo "SUMMARY: test_copies FAILED"; fi
exit "$fail"
