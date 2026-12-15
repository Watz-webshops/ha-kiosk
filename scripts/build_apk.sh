#!/usr/bin/env bash
# Builds the release APK and bundles it into the HA integration (custom_components/ha_kiosk/apk).
# Bump VERSION_CODE and VERSION_NAME in android/gradle.properties before each release.
set -euo pipefail
cd "$(dirname "$0")/../android"
GRADLE=${GRADLE:-./gradlew}
"$GRADLE" --no-daemon -q testReleaseUnitTest assembleRelease

APK=app/build/outputs/apk/release/app-release.apk
OUT=../custom_components/ha_kiosk/apk
CODE=$(grep '^VERSION_CODE=' gradle.properties | cut -d= -f2)
NAME=$(grep '^VERSION_NAME=' gradle.properties | cut -d= -f2)
mkdir -p "$OUT"
cp "$APK" "$OUT/ha-kiosk.apk"
SHA=$(sha256sum "$OUT/ha-kiosk.apk" | cut -d' ' -f1)
cat > "$OUT/version.json" <<JSON
{
  "version_code": $CODE,
  "version_name": "$NAME",
  "sha256": "$SHA",
  "filename": "ha-kiosk-$NAME.apk"
}
JSON
echo "Bundled HA Kiosk $NAME ($CODE) into $OUT"
