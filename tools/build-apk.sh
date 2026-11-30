#!/usr/bin/env bash
# Builds a fresh, installable APK. Every run bumps the build number, so no two APKs share a
# version and the phone always accepts the new one as an update.
#
#   tools/build-apk.sh
#
# Windows: run it from Git Bash, or from PowerShell with
#   & "$env:ProgramFiles\Git\bin\bash.exe" tools/build-apk.sh
#
# In order: refuse a dirty tree, run the unit tests (a number is never burned on a broken
# build), bump buildNumber, assemble as a SECOND Gradle invocation (versionCode is read at
# configuration time), check the packaged versionCode with aapt2, copy the APK to dist/, and
# commit the bump. It does not install or push anything.
#
# On Windows the local test step is skipped: the tests assume Android's '/' paths and some fail
# or hang on a Windows host. GitHub runs them on every push (.github/workflows/test.yml).

set -euo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO"
source tools/common.sh

say "Preflight"
if [[ -n "$(git status --porcelain)" ]]; then
    git status --short
    die "working tree is not clean — commit or stash first, so the APK matches a commit"
fi
echo "branch: $(git branch --show-current) @ $(git log -1 --format='%h %s')"

if [[ "$ON_WINDOWS" == 1 ]]; then
    say "Tests (skipped on Windows)"
    echo "GitHub runs them on every push: gh run list -R iwankurnia/files-android -w test -L 3"
else
    say "Tests"
    ./gradlew :app:testDebugUnitTest --console=plain -q
fi

say "Bump build number"
./gradlew :app:bumpBuildNumber --console=plain -q
CODE=$(prop buildNumber)
NAME="$(prop marketingVersion).$CODE"

say "Build $NAME ($CODE)"
./gradlew :app:assembleRelease --console=plain -q
APK=app/build/outputs/apk/release/app-release.apk

AAPT2=$(find_aapt2)
[[ -n "$AAPT2" && -x "$AAPT2" ]] || die "aapt2 not found under $ANDROID_HOME/build-tools"
# sed, not head: head closes the pipe early, which pipefail turns into a failure.
BADGING=$("$AAPT2" dump badging "$APK" | sed -n 1p)
echo "$BADGING"
[[ "$BADGING" == *"versionCode='$CODE'"* && "$BADGING" == *"versionName='$NAME'"* ]] \
    || die "APK version does not match version.properties ($NAME / $CODE)"

mkdir -p dist
OUT="dist/files-$NAME.apk"
cp "$APK" "$OUT"

git add version.properties
git commit -q -m "chore: build $NAME ($CODE)"

say "Done"
echo "APK: $REPO/$OUT"
echo "Install: adb install -r \"$REPO/$OUT\""
