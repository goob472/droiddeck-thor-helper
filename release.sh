#!/usr/bin/env bash
# Tests, builds, signs and publishes a release from this computer.
# Needs signing.properties (never committed) and a clean, pushed main branch.
set -euo pipefail
cd "$(dirname "$0")"
REPO=goob472/droiddeck-thor-helper
[ -f signing.properties ] || { echo "signing.properties is missing"; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "Commit your changes first"; exit 1; }
git fetch -q origin main
[ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] || { echo "Push main first"; exit 1; }

last=$(gh release view -R "$REPO" --json tagName -q .tagName)
code=$(( ${last##*.} + 1 )); version="1.0.$code"
echo "Building v$version (after $last)"
./gradlew --no-daemon -q :app:testReleaseUnitTest :app:assembleRelease -PversionCode="$code" -PversionName="$version"
mkdir -p build/release
apk="build/release/DDThorHelper-v$version.apk"
cp app/build/outputs/apk/release/app-release.apk "$apk"

# Android only installs an update signed with the same key as the installed app.
sdk=$(sed -n 's/^sdk.dir=//p' local.properties | sed 's/\\:/:/g; s/\\\\/\//g')
signer=$(ls -d "$sdk"/build-tools/*/lib/apksigner.jar | /usr/bin/sort -V | tail -1)
want=9da0e65944a3c49b41f9f3089df36914859275b0c9d5a92d89901633367923f5
got=$(java -jar "$signer" verify --print-certs "$apk" | sed -n 's/^.*certificate SHA-256 digest: //p' | head -1 | tr -d '\r')
[ "$got" = "$want" ] || { echo "Wrong signing key: $got"; exit 1; }

gh release create "v$version" "$apk" -R "$REPO" --title "v$version" --notes "${NOTES:-$(git log -1 --pretty=%B)}" --target "$(git rev-parse HEAD)"
