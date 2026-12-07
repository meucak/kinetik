#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
GRADLE_FILE="$ROOT_DIR/app/build.gradle.kts"
APK_OUT="$ROOT_DIR/app/build/outputs/apk/release/app-release.apk"
APK_LOCAL="/home/toshi/apps/apk/kinetik.apk"
DRIVE_DIR="gdrive:apps/kinetik"
APK_URL="https://drive.usercontent.google.com/download?id=1U1RcvQCOKZqLrTAn_F_rI0OuQ7GD3q8N&export=download&confirm=t"

cd "$ROOT_DIR"

VERSION_CODE="$(grep -E '^\s*versionCode\s*=' "$GRADLE_FILE" | head -n1 | sed -E 's/[^0-9]*([0-9]+).*/\1/')"
VERSION_NAME="$(grep -E '^\s*versionName\s*=' "$GRADLE_FILE" | head -n1 | sed -E 's/.*"([^"]+)".*/\1/')"
NOTES="${1:-Kinetik v${VERSION_NAME} (${VERSION_CODE})}"

echo "Building Kinetik v${VERSION_NAME} (versionCode=${VERSION_CODE})..."
./gradlew testDebugUnitTest assembleRelease

mkdir -p "$(dirname "$APK_LOCAL")"
cp -f "$APK_OUT" "$APK_LOCAL"

MANIFEST_TMP="$(mktemp /tmp/kinetik_version.XXXXXX.json)"
trap 'rm -f "$MANIFEST_TMP"' EXIT

cat > "$MANIFEST_TMP" <<EOF
{
  "versionCode": ${VERSION_CODE},
  "versionName": "${VERSION_NAME}",
  "apkUrl": "${APK_URL}",
  "notes": "${NOTES}"
}
EOF

echo "Uploading kinetik.apk, version.json, and README.md to ${DRIVE_DIR}..."
rclone copyto "$APK_LOCAL" "${DRIVE_DIR}/kinetik.apk"
rclone copyto "$MANIFEST_TMP" "${DRIVE_DIR}/version.json"
rclone copyto "$ROOT_DIR/README.md" "${DRIVE_DIR}/README.md"

echo "Published Kinetik v${VERSION_NAME} (${VERSION_CODE}) to Google Drive."
