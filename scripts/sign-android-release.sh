#!/usr/bin/env bash
# The build runs with the runner's disposable debug identity. Keep the real key
# on a separate runner, outside the checkout and out of the Gradle process.
set -euo pipefail

input=${1:?Expected the checked APK}
output=${2:?Expected a fresh output directory}
: "${APM_DEBUG_KEYSTORE_BASE64:?Configure the APM_DEBUG_KEYSTORE_BASE64 Actions secret before publishing}"

umask 077
keystore=$(mktemp)
trap 'rm -f "$keystore"' EXIT
printf '%s' "$APM_DEBUG_KEYSTORE_BASE64" | base64 --decode > "$keystore"
unset APM_DEBUG_KEYSTORE_BASE64

tools="$ANDROID_HOME/build-tools/34.0.0"
if [[ ! -x "$tools/apksigner" || ! -x "$tools/aapt" ]]; then
  "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" 'build-tools;34.0.0'
fi

version=$("$tools/aapt" dump badging "$input" | sed -n "s/^package: .* versionName='\([^']*\)'.*/\1/p")
if [[ ! "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "::error::Expected an APK versionName of X.Y.Z"
  exit 1
fi
if [[ -n "${GITHUB_REF_NAME:-}" && "$GITHUB_REF_NAME" != "v$version" ]]; then
  echo "::error::APK version $version does not match $GITHUB_REF_NAME"
  exit 1
fi

mkdir "$output"
name="APM-$version.apk"
# Match the project's minSdk 29 debug build, which uses APK Signature Scheme v2.
"$tools/apksigner" sign --ks "$keystore" --ks-key-alias androiddebugkey \
  --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled false --v2-signing-enabled true \
  --v3-signing-enabled false --v4-signing-enabled false \
  --out "$output/$name" "$input"

# Android upgrades require the same public certificate as every previous APM APK.
expected=a8eabdaa885800e189cb9bf0d7b725de0943e1767ce8b883b293f93dc5d5e133
cert=$("$tools/apksigner" verify --print-certs "$output/$name" |
  sed -n 's/^Signer #[0-9]* certificate SHA-256 digest: //p')
if [[ "$cert" != "$expected" ]]; then
  echo "::error::The signing certificate does not match the installed APM app"
  exit 1
fi
python3 scripts/verify-api-only.py "$output/$name"
cd "$output"
sha256sum "$name" > SHA256SUMS
sha256sum --check SHA256SUMS
